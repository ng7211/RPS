package server;

import common.dtos.Player;
import common.dtos.RoundResult;
import common.enums.FinishReason;
import common.enums.GamePhase;
import common.dtos.GameState;
import common.enums.Move;
import common.enums.Outcome;
import common.exceptions.*;
import replication.ReplicaState;

import java.util.*;

public class Game {
    private final int pointsToWin;
    private final RoundEvaluator evaluator;
    private final List<Player> players = new ArrayList<>(2);
    private final Map<Player, Move> pendingMoves = new HashMap<>();
    private final Map<Player, Integer> scores = new HashMap<>();
    private final List<RoundResult> history = new ArrayList<>();
    private GamePhase phase = GamePhase.WAITING;
    private int currentRound = 1;
    private Player winner = null;
    private FinishReason finishReason = FinishReason.NONE;



    public Game(int pointsToWin, RoundEvaluator evaluator) {
        if (pointsToWin < 1 || evaluator == null) throw new IllegalArgumentException("Points to win is too small or evaluator is null");
        this.pointsToWin = pointsToWin;
        this.evaluator = evaluator;
    }

    /**
     * Die Methode ermöglicht es einer Person dem Spiel beizutreten
     * @param player Person die dem Spiel beitreten will
     */
    public synchronized void addPlayer(Player player) {
        if (player == null) throw new IllegalArgumentException("Player is null");
        if (players.size() >= 2) throw new GameFullException("Game is already full, you can't join!");
        if (players.stream().anyMatch(p -> p.name().equals(player.name()))) throw new NameTakenException("Name is already taken!");

        players.add(player);
        scores.put(player, 0);

        if (players.size() == 2) phase = GamePhase.RUNNING;
    }

    /**
     * Diese Methode nimmt die Züge der Spieler an und evaluiert die Züge anschließend.
     * @param player Person die gerade ein Zug ausführt
     * @param move der Zug R/P/S
     * @return Entweder wird nichts zurückgegeben oder ein Rundenresultat
     */
    public synchronized Optional<RoundResult> submitMove(Player player, Move move) {
        requireKnown(player);
        if (phase != GamePhase.RUNNING) throw new InvalidMoveException("Move is invalid because the game is not running!");
        if (move == null) throw new InvalidMoveException("The move is invalid!");
        if (pendingMoves.containsKey(player)) throw new AlreadyMovedException("You have already made your move!");

        pendingMoves.put(player, move);

        if (pendingMoves.size() < 2) {
            return Optional.empty();
        } else {
            return Optional.of(evaluateRound());
        }
    }

    /**
     * Diese Methode löscht einen Spieler aus dem Spiel
     * @param player der Spieler der das Spiel verlassen will
     */
    public synchronized void removePlayer(Player player) {
        if (phase == GamePhase.FINISHED) return;

        requireKnown(player);

        if (phase == GamePhase.WAITING){
            players.remove(player);
            scores.remove(player);
        }

        if (phase == GamePhase.RUNNING) {
            Player otherPlayer = opponentOf(player);
            //Other Player is the winner because player left game
            finish(otherPlayer, FinishReason.FORFEIT);
        }
    }

    private int scoreAt(int position) {
        if (position >= players.size()) return 0;
        return scores.get(players.get(position));
    }

    /**
     * Die Methode gibt den aktuellen Spielzustand zurück
     * @return Der aktuelle Spielzustand
     */
    public synchronized GameState snapshot() {
        List<Player> playersCopy = new ArrayList<>(players);
        List<RoundResult> historyCopy = new ArrayList<>(history);
        return new GameState(playersCopy, scoreAt(0), scoreAt(1), currentRound,
                historyCopy, pointsToWin, phase, winner, finishReason);
    }

    /**
     * Die Methode gibt den Gegner vom Player zurück
     * @param player der aktuelle Spieler
     * @return Der Gegner.
     */
    public synchronized Player opponentOf(Player player) {
        if (players.size() != 2) throw new IllegalStateException();
        requireKnown(player);

        int indexOfGivenPlayer = players.indexOf(player);
        int indexOfOpponent = (indexOfGivenPlayer == 0) ? 1 : 0;

        return players.get(indexOfOpponent);
    }

    /**
     * Prüfung ob, dass Spiel zu Ende ist
     * @return True, wenn Spiel vorbei ist, false, wenn nicht.
     */
    public synchronized boolean isFinished() {
        return phase == GamePhase.FINISHED;
    }

    private void requireKnown(Player player) {
        if (! players.contains(player)) {
            throw new UnknownPlayerException("Player does not exist!");
        }
    }

    /**
     * Diese Methode evaluiert die Züge der Spieler in der aktuellen Runde
     * @return Resultat der Runde
     */
    private RoundResult evaluateRound() {
        Player player1 = players.getFirst();
        Player player2 = players.getLast();
        Move movePlayer1 = pendingMoves.get(player1);
        Move movePlayer2 = pendingMoves.get(player2);

        Outcome outcome = evaluator.evaluate(movePlayer1, movePlayer2);
        Player playerThatWonRound = null;
        if (outcome == Outcome.WINNERPLAYER1) playerThatWonRound = player1;
        if (outcome == Outcome.WINNERPLAYER2) playerThatWonRound = player2;

        if (outcome != Outcome.DRAW) {
            scores.replace(playerThatWonRound, scores.get(playerThatWonRound) + 1);
        }

        RoundResult roundResult = new RoundResult(currentRound, player1, movePlayer1, player2, movePlayer2, outcome);
        history.add(roundResult);
        pendingMoves.clear();

        if (playerThatWonRound != null) {
            if (scores.get(playerThatWonRound) >= pointsToWin) {
                finish(playerThatWonRound, FinishReason.SCORE);
            }
        }
        if (phase != GamePhase.FINISHED) {
            currentRound++;
        }

        return roundResult;
    }

    private void finish(Player winner, FinishReason finishReason) {
        if (winner == null || finishReason == FinishReason.NONE) throw new IllegalArgumentException();
        if (phase == GamePhase.FINISHED) return;
        this.winner = winner;
        this.finishReason = finishReason;
        phase = GamePhase.FINISHED;
        pendingMoves.clear();
    }

    /**
     * Kompletten inneren Zustand des Spiels speichern
     */
    public static final class Memento {
        private final List<Player> players;
        private final Map<Player, Move> pendingMoves;
        private final Map<Player, Integer> scores;
        private final List<RoundResult> history;
        private GamePhase phase;
        private int currentRound;
        private Player winner;
        private FinishReason finishReason;

        private Memento(Game g) {
            players = new ArrayList<>(g.players);
            pendingMoves = new HashMap<>(g.pendingMoves);
            scores = new HashMap<>(g.scores);
            history = new ArrayList<>(g.history);
            phase = g.phase;
            currentRound = g.currentRound;
            winner = g.winner;
            finishReason = g.finishReason;
        }

        public int currentRound() {
            return currentRound;
        }
    }

    public synchronized Memento save() {
        return new Memento(this);
    }

    /**
     * Setzt das Spiel auf einen frueher gemerkten Zustand zurueck.
     */
    public synchronized void restore(Memento m) {
        if (m == null) throw new IllegalArgumentException("Memento is null");
        players.clear();
        players.addAll(m.players);
        pendingMoves.clear();
        pendingMoves.putAll(m.pendingMoves);
        scores.clear();
        scores.putAll(m.scores);
        history.clear();
        history.addAll(m.history);
        phase = m.phase;
        currentRound = m.currentRound;
        winner = m.winner;
        finishReason = m.finishReason;
    }

    /**
     * Kompletter Zustand für die Replikation (inkl. offener Züge).
     */
    public synchronized ReplicaState exportState() {
        Map<String, Move> pending = new HashMap<>();
        pendingMoves.forEach((p, m) -> pending.put(p.name(), m));
        Map<String, Integer> sc = new HashMap<>();
        scores.forEach((p, s) -> sc.put(p.name(), s));
        return new ReplicaState(
                List.copyOf(players), pending, sc, List.copyOf(history),
                phase, currentRound, winner, finishReason);
    }

    /**
     * Übernimmt den Zustand eines anderen Replikats vollständig.
     */
    public synchronized void importState(ReplicaState s) {
        if (s == null) throw new IllegalArgumentException("state is null");
        players.clear();
        players.addAll(s.players());
        pendingMoves.clear();
        scores.clear();
        for (Player p : players) {
            Move m = s.pendingMoves().get(p.name());
            if (m != null) pendingMoves.put(p, m);
            scores.put(p, s.scores().getOrDefault(p.name(), 0));
        }
        history.clear();
        history.addAll(s.history());
        phase = s.phase();
        currentRound = s.currentRound();
        winner = s.winner();
        finishReason = s.finishReason();
    }
}