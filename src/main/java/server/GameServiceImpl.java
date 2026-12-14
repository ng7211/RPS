package server;

import clock.VectorClock;
import common.exceptions.NotYourTurnException;
import common.exceptions.UnknownPlayerException;
import common.dtos.*;
import common.enums.GamePhase;
import common.enums.Move;
import common.enums.MoveStatus;
import common.interfaces.GameListener;
import common.interfaces.GameService;
import common.interfaces.ListenerFactory;
import replication.ReplicaChangeListener;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public class GameServiceImpl implements GameService, ReplicaChangeListener {

    private final Game game;
    private final ListenerRegistry registry;
    private final Notifier notifier;
    private final ListenerFactory factory;
    private replication.ReplicaManager replica;   // null = lokaler Betrieb (LocalMain, Tests)


    public GameServiceImpl(Game game, ListenerRegistry registry, Notifier notifier, ListenerFactory factory) {
        if (game == null || registry == null || notifier == null || factory == null) throw new IllegalArgumentException("At least one parameter is null in GameServiceImpl");
        this.game = game;
        this.registry = registry;
        this.notifier = notifier;
        this.factory = factory;
    }

    /**
     * Player in das Spiel registrieren und den Gegner informieren
     * @param player Spieler der registriert wird
     * @param endpoint Adresse, unter der der Client die Rückrufe empfängt
     * @return Der Spielzustand
     */
    @Override
    public GameState register(Player player, CallbackEndpoint endpoint) {
        if (player == null || endpoint == null) throw new IllegalArgumentException("Player or endpoint is null");

        synchronized (lock()) {
            GameListener listener = factory.create(endpoint);
            game.addPlayer(player);

            if (replica != null) {
                replica.registerLocalPlayer(player.name());
            }

            registry.put(player, listener);
            GameState state = game.snapshot();

            if (state.gamePhase() == GamePhase.RUNNING) {
                notifier.opponentJoined(game.opponentOf(player), player);
            }
            publish(replication.ConitType.JOIN);
            return state;
        }
    }

    /**
     * Diese Methode setzt den Zugstatus entweder man wartet auf den Zug des Gegners, nachdem ein
     * Player einen Zug ausgeführt hat oder die Runde ist beendet, da beide Spieler ihre Züge ausgeführt haben.
     * @param player Der Spieler der seinen Zug ausführt
     * @param move (Rock/Paper/Scissors)
     * @return Status über die Züge (WAITING_FOR_OPPONENT/ROUND_COMPLETE)
     */
    @Override
    public MoveStatus submitMove(Player player, Move move) {
        synchronized (lock()) {
            if (replica != null && !replica.isPrimary()) {
                throw new NotYourTurnException("Not your turn - primary is " + replica.currentPrimary());
            }

            MoveStatus status = applyAndNotify(player, move);   // wirft bei ungültigem Zug -> nichts verteilen
            publish(replication.ConitType.MOVE);
            return status;
        }
    }

    /**
     *  Zug anwenden und bei Rundenende die Spieler benachrichtigen.
     */
    private MoveStatus applyAndNotify(Player player, Move move) {
        Optional<RoundResult> roundResult = game.submitMove(player, move);

        if (roundResult.isEmpty()) {
            return MoveStatus.WAITING_FOR_OPPONENT;
        }

        notifier.roundFinished(roundResult.get());

        if (game.isFinished()) {
            notifier.gameFinished(game.snapshot());
        }

        return MoveStatus.ROUND_COMPLETE;
    }

    /**
     * Diese Methode gibt den aktuellen Spielzustand zurück
     * @param player Mit player wird überprüft ob der Spieler im aktuellen Spiel ist
     * @return Der Spielzustand
     */
    @Override
    public GameState getState(Player player) {
        if (player == null) throw new IllegalArgumentException("Player is null");
        GameState state = game.snapshot();

        if (! state.players().contains(player)) throw new UnknownPlayerException("This player is not in current game");
        return state;
    }

    /**
     * Spieler verlässt Spiel, dabei wird geprüft, ob das Spiel schon zu Ende war, wenn nicht
     * gewinnt der Gegner. Gilt nur, wenn Spiel lief
     * @param player Spieler der das Spiel verlässt
     */
    @Override
    public void leave(Player player) {
        synchronized (lock()) {
            if (player == null) throw new IllegalArgumentException("Player is null");

            boolean wasFinished = game.isFinished();
            game.removePlayer(player);
            registry.remove(player);

            publish(replication.ConitType.LEAVE);

            if (!wasFinished && game.isFinished()) {
                notifier.gameFinished(game.snapshot());
            }
        }
    }

    /**
     * Ein anderer Server hat den Zustand geändert. Alt/Neu werden verglichen und lösen die
     * passenden Rückrufe aus. Notifier skippt Spieler, deren Client nicht an diesem Server hängt
     * (nicht in der lokalen Registry)
     * @param before vorheriger Spielzustand
     * @param after neuer Spielzustand
     */
    @Override
    public void onRemoteChange(GameState before, GameState after) {
        //neuer Gegner beigetreten
        for (Player p : after.players()) {
            if (!before.players().contains(p)) {
                for (Player other : after.players()) {
                    if (!other.equals(p)) notifier.opponentJoined(other, p);
                }
            }
        }
        //neue Rundenergebnisse
        for (int i = before.roundHistory().size(); i < after.roundHistory().size(); i++) {
            notifier.roundFinished(after.roundHistory().get(i));
        }
        //Spiel gerade zu Ende gegangen
        if (before.gamePhase() != GamePhase.FINISHED && after.gamePhase() == GamePhase.FINISHED) {
            notifier.gameFinished(after);
        }
    }

    public void setReplica(replication.ReplicaManager replica) {
        this.replica = replica;
    }

    /**Gemeinsame Sperre mit dem ReplicaManager, damit lokale und fremde Änderungen sich nicht mischen. */
    private Object lock() {
        return replica != null ? replica : this;
    }

    /**Nach einer lokalen Änderung an die anderen Server verteilen (nicht im lokalen Betrieb). */
    private void publish(replication.ConitType type) {
        if (replica != null) {
            replica.publishLocalChange(type, replica.nextPrimary());   // Primary-Wechsel
        }
    }
}
