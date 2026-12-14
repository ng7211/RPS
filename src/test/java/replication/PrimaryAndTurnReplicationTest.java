// AI-GENERATED-START: JUnit 5 Tests für nextPrimary(), playerServers in ConitDTO und NotYourTurnException - 14.12.2026
package replication;

import common.dtos.CallbackEndpoint;
import common.dtos.Player;
import common.enums.Move;
import common.enums.MoveStatus;
import common.exceptions.NotYourTurnException;
import common.interfaces.GameListener;
import common.interfaces.ListenerFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import rpc.RpcException;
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

public class PrimaryAndTurnReplicationTest {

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

    private static class NoopListener implements GameListener {
        @Override public void onOpponentJoined(Player opponent) {}
        @Override public void onRoundFinished(common.dtos.RoundResult roundResult) {}
        @Override public void onGameFinished(common.dtos.GameState gameState) {}
    }

    private Game game;
    private ReplicaManager replica1;
    private Player alice;
    private Player bob;

    @BeforeEach
    void setUp() {
        game = new Game(2, new ClassicRules());
        replica1 = new ReplicaManager("server-1", game);
        alice = new Player(1, "Alice");
        bob = new Player(2, "Bob");
    }

    private GameServiceImpl createService(ReplicaManager replica) {
        ListenerRegistry registry = new ListenerRegistry();
        Notifier notifier = new Notifier(registry);
        Map<CallbackEndpoint, GameListener> listeners = new HashMap<>();
        ListenerFactory factory = ep -> listeners.computeIfAbsent(ep, k -> new NoopListener());
        GameServiceImpl service = new GameServiceImpl(game, registry, notifier, factory);
        service.setReplica(replica);
        return service;
    }

    // ---------------------------------------------------------
    // 1. nextPrimary() & playerServers
    // ---------------------------------------------------------

    @Test
    void testNextPrimaryInWaitingUndNachSpielendeBehaeltPrimary() {
        // Phase WAITING (0 oder 1 Spieler) -> bleibt beim aktuellen Primary
        assertEquals("server-1", replica1.nextPrimary());

        game.addPlayer(alice);
        replica1.registerLocalPlayer("Alice");
        assertEquals("server-1", replica1.nextPrimary());

        // Nach Sieg durch FORFEIT ist Phase FINISHED -> bleibt beim aktuellen Primary
        game.addPlayer(bob);
        game.removePlayer(alice);
        assertTrue(game.isFinished());
        assertEquals("server-1", replica1.nextPrimary());
    }

    @Test
    void testNextPrimaryWechseltZwischenSpielernUndRunden() {
        ReplicaManager replica2 = new ReplicaManager("server-2", new Game(2, new ClassicRules()));
        RecordingPeers peers1 = new RecordingPeers();
        replica1.setPeers(peers1);

        GameServiceImpl service1 = createService(replica1);

        // Alice meldet sich an server-1 an
        service1.register(alice, new CallbackEndpoint("localhost", 8081, "/conn/alice"));
        ConitDTO joinAlice = peers1.updates.get(0);
        assertEquals(Map.of("Alice", "server-1"), joinAlice.playerServers());

        // Simuliere: Bob tritt auf server-2 bei und server-1 erhält das Update mit playerServers
        Game remoteBobGame = new Game(2, new ClassicRules());
        remoteBobGame.addPlayer(alice);
        remoteBobGame.addPlayer(bob);
        ReplicaState stateWithBob = remoteBobGame.exportState();
        ConitDTO joinBobFromServer2 = new ConitDTO(
                ReplicaManager.CONIT_ID, 2L, "server-2", "server-1",
                Map.of("Alice", "server-1", "Bob", "server-2"),
                Map.of("server-2", 1), ConitType.JOIN, stateWithBob
        );
        replica1.update(joinBobFromServer2);

        // Runde 1 startet (ungerade Runde): Starter ist Spieler 0 (Alice -> server-1)
        assertEquals("server-1", replica1.nextPrimary());

        // Alice zieht in Runde 1 -> jetzt ist Spieler 1 (Bob -> server-2) dran
        game.submitMove(alice, Move.ROCK);
        assertEquals("server-2", replica1.nextPrimary());

        // Bob zieht in Runde 1 -> Runde 1 beendet, Runde 2 startet (gerade Runde):
        // starter = players.get((2 - 1) % 2) = players.get(1) = Bob -> server-2
        game.submitMove(bob, Move.SCISSORS);
        assertEquals(2, game.snapshot().currentRound());
        assertEquals("server-2", replica1.nextPrimary());

        // Bob zieht in Runde 2 -> other = players.get(2 % 2) = Alice -> server-1
        game.submitMove(bob, Move.PAPER);
        assertEquals("server-1", replica1.nextPrimary());
    }

    @Test
    void testNextPrimarySonderfallWennNurOtherGezogenHat() {
        game.addPlayer(alice);
        game.addPlayer(bob);
        replica1.registerLocalPlayer("Alice");

        // Bob (Index 1) zieht in Runde 1 (Starter wäre Index 0 = Alice), bevor Alice gezogen hat
        game.submitMove(bob, Move.ROCK);

        // Da pendingMoves nicht leer ist und starter (Alice) noch nicht gezogen hat -> starter (Alice -> server-1)
        assertEquals("server-1", replica1.nextPrimary());
    }

    @Test
    void testNextPrimaryFaelltAufPrimaryZurueckWennSpielerNichtInPlayerServers() {
        game.addPlayer(alice);
        game.addPlayer(bob);
        // Weder Alice noch Bob wurden in playerServers registriert

        assertEquals("server-1", replica1.nextPrimary());
    }

    // ---------------------------------------------------------
    // 2. NotYourTurnException im GameServiceImpl & RpcException
    // ---------------------------------------------------------

    @Test
    void testSubmitMoveWirftNotYourTurnWennNichtPrimaryUndPubliziertNichts() {
        RecordingPeers peers = new RecordingPeers();
        replica1.setPeers(peers);
        GameServiceImpl service = createService(replica1);

        service.register(alice, new CallbackEndpoint("localhost", 8081, "/conn/alice"));
        service.register(bob, new CallbackEndpoint("localhost", 8082, "/conn/bob"));
        int updatesBefore = peers.updates.size();

        // Primary auf einen anderen Server setzen, damit replica1 nicht Primary ist
        replica1.publishLocalChange(ConitType.MOVE, "server-2");
        assertFalse(replica1.isPrimary());
        int updatesAfterPrimaryChange = peers.updates.size();

        NotYourTurnException ex = assertThrows(
                NotYourTurnException.class,
                () -> service.submitMove(alice, Move.ROCK)
        );
        assertTrue(ex.getMessage().contains("server-2"));

        // Es darf kein weiterer MOVE-Conit versendet worden sein
        assertEquals(updatesAfterPrimaryChange, peers.updates.size());
        assertTrue(updatesAfterPrimaryChange > updatesBefore);
    }

    @Test
    void testSubmitMoveErlaubtWennPrimaryUndPubliziertMove() {
        RecordingPeers peers = new RecordingPeers();
        replica1.setPeers(peers);
        GameServiceImpl service = createService(replica1);

        service.register(alice, new CallbackEndpoint("localhost", 8081, "/conn/alice"));
        service.register(bob, new CallbackEndpoint("localhost", 8082, "/conn/bob"));
        int countBeforeMove = peers.updates.size();

        assertTrue(replica1.isPrimary());
        MoveStatus status = service.submitMove(alice, Move.ROCK);

        assertEquals(MoveStatus.WAITING_FOR_OPPONENT, status);
        assertEquals(countBeforeMove + 1, peers.updates.size());
        assertEquals(ConitType.MOVE, peers.updates.getLast().type());
    }

    @Test
    void testNotYourTurnExceptionRpcMappingRoundtrip() {
        String msg = "Not your turn - primary is server-2";
        NotYourTurnException original = new NotYourTurnException(msg);

        int code = RpcException.codeFor(original);
        assertEquals(RpcException.NOT_YOUR_TURN, code);
        assertEquals(1006, code);

        RuntimeException restored = RpcException.toException(code, msg);
        assertInstanceOf(NotYourTurnException.class, restored);
        assertEquals(msg, restored.getMessage());
    }
}
// AI-GENERATED-END