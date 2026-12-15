// AI-GENERATED-START: Angepasste JUnit 5 Tests für ReplicaManager.update(), onRemoteChange() und Replica-Integration - 15.12.2026
package replication;

import common.dtos.CallbackEndpoint;
import common.dtos.GameState;
import common.dtos.Player;
import common.dtos.RoundResult;
import common.enums.FinishReason;
import common.enums.GamePhase;
import common.enums.Move;
import common.enums.Outcome;
import common.exceptions.InvalidMoveException;
import common.interfaces.GameListener;
import common.interfaces.ListenerFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import server.ClassicRules;
import server.Game;
import server.GameServiceImpl;
import server.ListenerRegistry;
import server.Notifier;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

public class ReplicaUpdateAndRemoteChangeTest {

    private static class RecordingListener implements GameListener {
        final List<Player> joinedOpponents = new ArrayList<>();
        final List<RoundResult> finishedRounds = new ArrayList<>();
        final List<GameState> finishedGames = new ArrayList<>();

        @Override
        public void onOpponentJoined(Player opponent) {
            joinedOpponents.add(opponent);
        }

        @Override
        public void onRoundFinished(RoundResult roundResult) {
            finishedRounds.add(roundResult);
        }

        @Override
        public void onGameFinished(GameState gameState) {
            finishedGames.add(gameState);
        }
    }

    private static class RecordingChangeListener implements ReplicaChangeListener {
        int callCount = 0;
        GameState lastBefore;
        GameState lastAfter;

        @Override
        public void onRemoteChange(GameState before, GameState after) {
            callCount++;
            lastBefore = before;
            lastAfter = after;
        }
    }

    private static class RecordingPeers implements ReplicationService {
        final List<ConitDTO> updates = new ArrayList<>();

        @Override
        public void hello(String serverName) {}

        @Override
        public void syncState(String targetServer, ConitDTO conit) {}

        @Override
        public void update(ConitDTO conit) {
            updates.add(conit);
        }

        @Override
        public void bye(String serverName) {}
    }

    private Game game;
    private ReplicaManager replica;
    private Player alice;
    private Player bob;

    @BeforeEach
    void setUp() {
        game = new Game(2, new ClassicRules());
        replica = new ReplicaManager("server-1", game);
        alice = new Player(1, "Alice");
        bob = new Player(2, "Bob");
    }

    private ReplicaState stateWithPlayers(GamePhase phase, int round, Map<String, Integer> scores, List<RoundResult> history, Player winner, FinishReason reason) {
        List<Player> players = new ArrayList<>();
        if (scores.containsKey("Alice")) players.add(alice);
        if (scores.containsKey("Bob")) players.add(bob);
        return new ReplicaState(players, Map.of(), scores, history, phase, round, winner, reason);
    }

    // ---------------------------------------------------------
    // 1. ReplicaManager.update(...) & currentPrimary()
    // ---------------------------------------------------------

    @Test
    void testUpdateIgnoriertGleicheOderAeltereVersion() {
        game.addPlayer(alice);
        GameState initialState = game.snapshot();
        RecordingChangeListener changeListener = new RecordingChangeListener();
        replica.setChangeListener(changeListener);

        // Version 0 auf initialer Version 0 (kein JOIN von anderem Server) -> ignoriert
        ConitDTO v0Conit = new ConitDTO(
                ReplicaManager.CONIT_ID, 0L, "server-2", "server-2",
                Map.of("Alice", "server-1", "Bob", "server-2"),
                Map.of("server-2", 5), ConitType.MOVE,
                stateWithPlayers(GamePhase.WAITING, 1, Map.of("Alice", 0, "Bob", 0), List.of(), null, FinishReason.NONE)
        );
        replica.update(v0Conit);

        assertEquals(0L, replica.version());
        assertEquals("server-1", replica.currentPrimary());
        assertEquals(initialState, game.snapshot());
        assertEquals(0, changeListener.callCount);

        // Version 1 anwenden und auf Version 2 heben
        ConitDTO v1Conit = new ConitDTO(
                ReplicaManager.CONIT_ID, 1L, "server-2", "server-2",
                Map.of("Alice", "server-1"),
                Map.of("server-2", 1), ConitType.JOIN,
                stateWithPlayers(GamePhase.WAITING, 1, Map.of("Alice", 0), List.of(), null, FinishReason.NONE)
        );
        replica.update(v1Conit);

        ConitDTO v2Conit = new ConitDTO(
                ReplicaManager.CONIT_ID, 2L, "server-2", "server-2",
                Map.of("Alice", "server-1", "Bob", "server-2"),
                Map.of("server-2", 2), ConitType.JOIN,
                stateWithPlayers(GamePhase.RUNNING, 1, Map.of("Alice", 0, "Bob", 0), List.of(), null, FinishReason.NONE)
        );
        replica.update(v2Conit);
        assertEquals(2L, replica.version());
        assertEquals(2, changeListener.callCount);

        // Danach Version 1 und Version 2 erneut senden -> beide werden verworfen
        ConitDTO v1OlderConit = new ConitDTO(
                ReplicaManager.CONIT_ID, 1L, "server-2", "server-1",
                Map.of("Alice", "server-1"),
                Map.of("server-2", 9), ConitType.MOVE,
                stateWithPlayers(GamePhase.WAITING, 1, Map.of("Alice", 0), List.of(), null, FinishReason.NONE)
        );
        replica.update(v1OlderConit);
        replica.update(v2Conit);

        assertEquals(2L, replica.version());
        assertEquals("server-2", replica.currentPrimary());
        assertEquals(2, changeListener.callCount);
    }

    @Test
    void testUpdateWendetNeuereVersionAnAktualisiertPrimaryUndClock() {
        RecordingChangeListener changeListener = new RecordingChangeListener();
        replica.setChangeListener(changeListener);

        ConitDTO conit = new ConitDTO(
                ReplicaManager.CONIT_ID, 1L, "server-2", "server-2",
                Map.of("Alice", "server-1", "Bob", "server-2"),
                Map.of("server-2", 3), ConitType.JOIN,
                stateWithPlayers(GamePhase.RUNNING, 1, Map.of("Alice", 0, "Bob", 0), List.of(), null, FinishReason.NONE)
        );

        replica.update(conit);

        assertEquals(1L, replica.version());
        assertEquals("server-2", replica.currentPrimary());
        assertFalse(replica.isPrimary());
        assertEquals(GamePhase.RUNNING, game.snapshot().gamePhase());
        assertEquals(1, changeListener.callCount);
        assertEquals(GamePhase.WAITING, changeListener.lastBefore.gamePhase());
        assertEquals(GamePhase.RUNNING, changeListener.lastAfter.gamePhase());

        ConitDTO nextLocal = replica.publishLocalChange(ConitType.MOVE, "server-1");
        assertEquals(2L, nextLocal.version());
        assertEquals(2, nextLocal.vectorClock().get("server-1"));
        assertEquals(3, nextLocal.vectorClock().get("server-2"));
    }

    @Test
    void testUpdateOhneChangeListenerUndMitLeererVectorClock() {
        replica.setChangeListener(null);

        ConitDTO conit = new ConitDTO(
                ReplicaManager.CONIT_ID, 1L, "server-2", "server-1",
                Map.of("Alice", "server-1"),
                Map.of(), ConitType.JOIN,
                stateWithPlayers(GamePhase.WAITING, 1, Map.of("Alice", 0), List.of(), null, FinishReason.NONE)
        );

        assertDoesNotThrow(() -> replica.update(conit));
        assertEquals(1L, replica.version());
        assertTrue(replica.isPrimary());
    }

    @Test
    void testUpdateMitNullStateWirftExceptionUndAendertVersionNicht() {
        ConitDTO brokenConit = new ConitDTO(
                ReplicaManager.CONIT_ID, 1L, "server-2", "server-2",
                Map.of(),
                Map.of("server-2", 1), ConitType.JOIN, null
        );

        assertThrows(IllegalArgumentException.class, () -> replica.update(brokenConit));
        assertEquals(0L, replica.version());
        assertEquals("server-1", replica.currentPrimary());
    }

    @Test
    void testUpdateMitNullConitWirftNullPointerException() {
        assertThrows(NullPointerException.class, () -> replica.update(null));
    }

    // ---------------------------------------------------------
    // 2. GameServiceImpl.onRemoteChange(...)
    // ---------------------------------------------------------

    @Test
    void testOnRemoteChangeBenachrichtigtNurBestehendenSpielerBeiJoin() {
        ListenerRegistry registry = new ListenerRegistry();
        Notifier notifier = new Notifier(registry);
        RecordingListener aliceListener = new RecordingListener();
        RecordingListener bobListener = new RecordingListener();

        ListenerFactory factory = ep -> ep.path().contains("alice") ? aliceListener : bobListener;
        GameServiceImpl service = new GameServiceImpl(game, registry, notifier, factory);
        replica.setChangeListener(service);

        service.register(alice, new CallbackEndpoint("localhost", 8080, "/conn/alice"));
        registry.put(bob, bobListener);

        GameState before = game.snapshot();
        GameState after = new GameState(
                List.of(alice, bob), 0, 0, 1, List.of(), 2, GamePhase.RUNNING, null, FinishReason.NONE
        );

        service.onRemoteChange(before, after);

        assertEquals(List.of(bob), aliceListener.joinedOpponents, "Alice muss über Bobs Beitritt informiert werden");
        assertTrue(bobListener.joinedOpponents.isEmpty(), "Neu beigetretener Spieler Bob darf nicht als eigener Gegner gemeldet werden");
        assertTrue(aliceListener.finishedRounds.isEmpty());
        assertTrue(aliceListener.finishedGames.isEmpty());
    }

    @Test
    void testOnRemoteChangeMeldetNeueRundenUndSpielende() {
        ListenerRegistry registry = new ListenerRegistry();
        Notifier notifier = new Notifier(registry);
        RecordingListener aliceListener = new RecordingListener();
        ListenerFactory factory = ep -> aliceListener;
        GameServiceImpl service = new GameServiceImpl(game, registry, notifier, factory);
        replica.setChangeListener(service);

        service.register(alice, new CallbackEndpoint("localhost", 8080, "/conn/alice"));

        RoundResult r1 = new RoundResult(1, alice, Move.ROCK, bob, Move.SCISSORS, Outcome.WINNERPLAYER1);
        RoundResult r2 = new RoundResult(2, alice, Move.PAPER, bob, Move.ROCK, Outcome.WINNERPLAYER1);

        GameState before = new GameState(
                List.of(alice, bob), 0, 0, 1, List.of(), 2, GamePhase.RUNNING, null, FinishReason.NONE
        );
        GameState after = new GameState(
                List.of(alice, bob), 2, 0, 3, List.of(r1, r2), 2, GamePhase.FINISHED, alice, FinishReason.SCORE
        );

        service.onRemoteChange(before, after);

        assertEquals(List.of(r1, r2), aliceListener.finishedRounds);
        assertEquals(List.of(after), aliceListener.finishedGames);
    }

    @Test
    void testOnRemoteChangeLoestKeinZweitesGameFinishedAusWennSchonFinished() {
        ListenerRegistry registry = new ListenerRegistry();
        Notifier notifier = new Notifier(registry);
        RecordingListener aliceListener = new RecordingListener();
        GameServiceImpl service = new GameServiceImpl(game, registry, notifier, ep -> aliceListener);
        service.register(alice, new CallbackEndpoint("localhost", 8080, "/conn/alice"));

        GameState finishedBefore = new GameState(
                List.of(alice, bob), 2, 0, 3, List.of(), 2, GamePhase.FINISHED, alice, FinishReason.SCORE
        );
        GameState finishedAfter = new GameState(
                List.of(alice, bob), 2, 0, 3, List.of(), 2, GamePhase.FINISHED, alice, FinishReason.SCORE
        );

        service.onRemoteChange(finishedBefore, finishedAfter);

        assertTrue(aliceListener.finishedGames.isEmpty());
    }

    // ---------------------------------------------------------
    // 3. Zusammenspiel GameServiceImpl + ReplicaManager
    // ---------------------------------------------------------

    @Test
    void testGameServiceImplPubliziertJoinMoveUndLeaveAberNichtBeiUngueltigemZug() {
        RecordingPeers peers = new RecordingPeers();
        replica.setPeers(peers);

        ListenerRegistry registry = new ListenerRegistry();
        Notifier notifier = new Notifier(registry);
        Map<CallbackEndpoint, GameListener> listeners = new HashMap<>();
        ListenerFactory factory = ep -> listeners.computeIfAbsent(ep, k -> new RecordingListener());

        GameServiceImpl service = new GameServiceImpl(game, registry, notifier, factory);
        service.setReplica(replica);

        service.register(alice, new CallbackEndpoint("localhost", 8080, "/conn/alice"));
        service.register(bob, new CallbackEndpoint("localhost", 8081, "/conn/bob"));
        assertEquals(2, peers.updates.size());
        assertEquals(ConitType.JOIN, peers.updates.get(0).type());
        assertEquals(ConitType.JOIN, peers.updates.get(1).type());
        assertEquals(Map.of("Alice", "server-1", "Bob", "server-1"), peers.updates.get(1).playerServers());

        // Ungültiger Zug (null) im laufenden Spiel darf keinen MOVE-Conit publizieren
        assertThrows(InvalidMoveException.class, () -> service.submitMove(alice, null));
        assertEquals(2, peers.updates.size());

        // Gültiger Zug publiziert MOVE (da beide Spieler auf server-1 liegen, bleibt server-1 Primary)
        service.submitMove(alice, Move.ROCK);
        assertEquals(3, peers.updates.size());
        assertEquals(ConitType.MOVE, peers.updates.get(2).type());

        // Leave publiziert LEAVE
        service.leave(alice);
        assertEquals(4, peers.updates.size());
        assertEquals(ConitType.LEAVE, peers.updates.get(3).type());
    }
}
// AI-GENERATED-END