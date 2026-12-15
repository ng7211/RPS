// AI-GENERATED-START: JUnit 5 Tests für hello, syncState, bye, RUNNING-Guard in mergeJoin und status() - 15.12.2026
package replication;

import common.dtos.GameState;
import common.dtos.Player;
import common.enums.FinishReason;
import common.enums.GamePhase;
import common.enums.Move;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import server.ClassicRules;
import server.Game;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

public class ReplicaSyncByeAndLifecycleTest {

    private record SyncCall(String targetServer, ConitDTO conit) {}

    private static class RecordingPeers implements ReplicationService {
        final List<String> hellos = new ArrayList<>();
        final List<SyncCall> syncCalls = new ArrayList<>();
        final List<ConitDTO> updates = new ArrayList<>();
        final List<String> byes = new ArrayList<>();

        @Override
        public void hello(String serverName) {
            hellos.add(serverName);
        }

        @Override
        public void syncState(String targetServer, ConitDTO conit) {
            syncCalls.add(new SyncCall(targetServer, conit));
        }

        @Override
        public void update(ConitDTO conit) {
            updates.add(conit);
        }

        @Override
        public void bye(String serverName) {
            byes.add(serverName);
        }
    }

    private static class RecordingChangeListener implements ReplicaChangeListener {
        final List<GameState> befores = new ArrayList<>();
        final List<GameState> afters = new ArrayList<>();

        @Override
        public void onRemoteChange(GameState before, GameState after) {
            befores.add(before);
            afters.add(after);
        }

        int count() {
            return afters.size();
        }
    }

    private Game game;
    private ReplicaManager replica;
    private Player alice;
    private Player bob;
    private RecordingPeers peers;

    @BeforeEach
    void setUp() {
        game = new Game(2, new ClassicRules());
        replica = new ReplicaManager("server-1", game);
        peers = new RecordingPeers();
        alice = new Player(1, "Alice");
        bob = new Player(2, "Bob");
    }

    private ReplicaState runningStateWithPlayers() {
        return new ReplicaState(
                List.of(alice, bob),
                Map.of(),
                Map.of("Alice", 0, "Bob", 0),
                List.of(),
                GamePhase.RUNNING,
                1,
                null,
                FinishReason.NONE
        );
    }

    // ---------------------------------------------------------
    // 1. hello(...) & syncState(...)
    // ---------------------------------------------------------

    @Test
    void testHelloSendetKeinSyncStateOhnePeersOderOhneSpieler() {
        RecordingPeers peers = new RecordingPeers();

        // Peers null, Spieler vorhanden -> kein Fehler
        assertDoesNotThrow(() -> {
            game.addPlayer(alice);
            replica.hello("server-2");
        });

        // Neues ReplicaManager ohne Spieler mit Peers -> kein syncState
        Game emptyGame = new Game(2, new ClassicRules());
        ReplicaManager emptyReplica = new ReplicaManager("server-1", emptyGame);
        emptyReplica.setPeers(peers);
        emptyReplica.hello("server-2");

        assertTrue(peers.syncCalls.isEmpty());
        assertTrue(peers.updates.isEmpty());
    }

    @Test
    void testHelloSendetStateSyncGezieltAnNeuenServer() {
        RecordingPeers peers = new RecordingPeers();
        replica.setPeers(peers);

        game.addPlayer(alice);
        replica.registerLocalPlayer("Alice");
        replica.publishLocalChange(ConitType.JOIN, "server-1");
        int updatesBeforeHello = peers.updates.size();

        replica.hello("server-2");

        assertEquals(1, peers.syncCalls.size());
        assertEquals(updatesBeforeHello, peers.updates.size(), "hello darf update() nicht aufrufen");

        SyncCall call = peers.syncCalls.getFirst();
        assertEquals("server-2", call.targetServer());
        ConitDTO sync = call.conit();
        assertEquals(ReplicaManager.CONIT_ID, sync.conitId());
        assertEquals(ConitType.STATE_SYNC, sync.type());
        assertEquals(1L, sync.version());
        assertEquals("server-1", sync.origin());
        assertEquals("server-1", sync.primary());
        assertEquals(Map.of("Alice", "server-1"), sync.playerServers());
        assertEquals(2, sync.vectorClock().get("server-1"), "hello muss Vektoruhr ticken");
        assertEquals(List.of(alice), sync.state().players());
    }

    @Test
    void testSyncStateIgnoriertFremdenTargetServer() {
        RecordingChangeListener listener = new RecordingChangeListener();
        replica.setChangeListener(listener);

        ConitDTO syncForServer2 = new ConitDTO(
                ReplicaManager.CONIT_ID, 3L, "server-2", "server-2",
                Map.of("Alice", "server-2", "Bob", "server-2"),
                Map.of("server-2", 3), ConitType.STATE_SYNC, runningStateWithPlayers()
        );

        replica.syncState("server-2", syncForServer2);

        assertEquals(0L, replica.version());
        assertEquals(GamePhase.WAITING, game.snapshot().gamePhase());
        assertEquals(0, listener.count());
    }

    @Test
    void testSyncStateUebernimmtNeuereVersionRaeumtAltesHoldBackUndGibtNachfolgerFrei() {
        RecordingChangeListener listener = new RecordingChangeListener();
        replica.setChangeListener(listener);

        // Zu früh angekommene Conits: v2 (wird durch v3-Sync überholt/bereinigt) und v4 (soll nach v3 freigegeben werden)
        ReplicaState stateV2 = new ReplicaState(
                List.of(alice, bob), Map.of(), Map.of("Alice", 0, "Bob", 0),
                List.of(), GamePhase.RUNNING, 1, null, FinishReason.NONE
        );
        ReplicaState stateV3 = new ReplicaState(
                List.of(alice, bob), Map.of("Alice", Move.ROCK), Map.of("Alice", 0, "Bob", 0),
                List.of(), GamePhase.RUNNING, 1, null, FinishReason.NONE
        );
        ReplicaState stateV4 = new ReplicaState(
                List.of(alice, bob), Map.of("Alice", Move.ROCK, "Bob", Move.SCISSORS), Map.of("Alice", 0, "Bob", 0),
                List.of(), GamePhase.RUNNING, 1, null, FinishReason.NONE
        );

        replica.update(new ConitDTO(
                ReplicaManager.CONIT_ID, 2L, "server-2", "server-2",
                Map.of("Alice", "server-1", "Bob", "server-2"),
                Map.of("server-2", 2), ConitType.MOVE, stateV2
        ));
        replica.update(new ConitDTO(
                ReplicaManager.CONIT_ID, 4L, "server-2", "server-1",
                Map.of("Alice", "server-1", "Bob", "server-2"),
                Map.of("server-2", 4), ConitType.MOVE, stateV4
        ));
        assertEquals(0L, replica.version());

        // Sync auf v3 -> übernimmt v3 und gibt sofort v4 aus Hold-Back frei
        ConitDTO syncV3 = new ConitDTO(
                ReplicaManager.CONIT_ID, 3L, "server-2", "server-2",
                Map.of("Alice", "server-1", "Bob", "server-2"),
                Map.of("server-2", 3), ConitType.STATE_SYNC, stateV3
        );
        replica.syncState("server-1", syncV3);

        assertEquals(4L, replica.version());
        assertEquals("server-1", replica.currentPrimary());
        assertEquals(2, listener.count(), "v3 und anschließend v4 müssen angewendet worden sein");
    }

    @Test
    void testSyncStateMitGleicherOderKleinererVersionFuehrtMergeJoinAus() {
        RecordingChangeListener listener = new RecordingChangeListener();
        replica.setChangeListener(listener);

        game.addPlayer(alice);
        replica.registerLocalPlayer("Alice");
        replica.publishLocalChange(ConitType.JOIN, "server-1"); // v1

        ConitDTO syncSameVersionWithBob = new ConitDTO(
                ReplicaManager.CONIT_ID, 1L, "server-2", "server-2",
                Map.of("Alice", "server-1", "Bob", "server-2"),
                Map.of("server-2", 2), ConitType.STATE_SYNC, runningStateWithPlayers()
        );

        replica.syncState("server-1", syncSameVersionWithBob);

        assertEquals(GamePhase.RUNNING, game.snapshot().gamePhase());
        assertEquals(List.of(alice, bob), game.snapshot().players());
        assertEquals(1, listener.count());
    }

    @Test
    void testMergeJoinWirdIgnoriertWennSpielBereitsLaeuft() {
        RecordingChangeListener listener = new RecordingChangeListener();
        replica.setChangeListener(listener);

        game.addPlayer(alice);
        game.addPlayer(bob);
        replica.registerLocalPlayer("Alice");
        replica.registerLocalPlayer("Bob");
        replica.publishLocalChange(ConitType.JOIN, "server-1"); // v1, phase = RUNNING

        Player charlie = new Player(3, "Charlie");
        ReplicaState stateWithCharlie = new ReplicaState(
                List.of(alice, charlie), Map.of(), Map.of("Alice", 0, "Charlie", 0),
                List.of(), GamePhase.WAITING, 1, null, FinishReason.NONE
        );

        replica.syncState("server-1", new ConitDTO(
                ReplicaManager.CONIT_ID, 1L, "server-2", "server-2",
                Map.of("Alice", "server-1", "Charlie", "server-2"),
                Map.of("server-2", 5), ConitType.STATE_SYNC, stateWithCharlie
        ));

        assertEquals(GamePhase.RUNNING, game.snapshot().gamePhase());
        assertEquals(List.of(alice, bob), game.snapshot().players(), "Laufendes Spiel darf durch mergeJoin nicht überschrieben werden");
        assertEquals(0, listener.count());
    }

    // ---------------------------------------------------------
    // 2. bye(...) & status()
    // ---------------------------------------------------------

    @Test
    void testByeEntferntSpielerVonRemoteServerUndLaesstGegnerGewinnen() {
        RecordingChangeListener listener = new RecordingChangeListener();
        replica.setChangeListener(listener);

        // Alice auf server-1, Bob auf server-2; server-2 ist aktuell Primary
        game.addPlayer(alice);
        game.addPlayer(bob);
        replica.registerLocalPlayer("Alice");
        replica.update(new ConitDTO(
                ReplicaManager.CONIT_ID, 1L, "server-2", "server-2",
                Map.of("Alice", "server-1", "Bob", "server-2"),
                Map.of("server-2", 1), ConitType.JOIN, runningStateWithPlayers()
        ));
        assertEquals("server-2", replica.currentPrimary());

        replica.bye("server-2");

        GameState snap = game.snapshot();
        assertTrue(game.isFinished());
        assertEquals(GamePhase.FINISHED, snap.gamePhase());
        assertEquals(alice, snap.winner());
        assertEquals(FinishReason.FORFEIT, snap.reasonForEnd());
        assertEquals("server-1", replica.currentPrimary(), "server-1 muss Primary-Rolle übernehmen");
        assertTrue(replica.isPrimary());

        // 1. onRemoteChange aus update(v1), 2. onRemoteChange aus bye("server-2") mit Spielende
        assertEquals(2, listener.count());
        assertEquals(GamePhase.FINISHED, listener.afters.getLast().gamePhase());
        assertEquals(alice, listener.afters.getLast().winner());
    }

    @Test
    void testByeOhneBetroffeneSpielerLoestKeinRemoteChangeAus() {
        RecordingChangeListener listener = new RecordingChangeListener();
        replica.setChangeListener(listener);

        game.addPlayer(alice);
        replica.registerLocalPlayer("Alice");

        replica.bye("unbekannter-server");

        assertEquals(GamePhase.WAITING, game.snapshot().gamePhase());
        assertEquals(0, listener.count());
        assertEquals("server-1", replica.currentPrimary());
    }

    @Test
    void testStatusEnthaeltKerninformationen() {
        game.addPlayer(alice);
        replica.registerLocalPlayer("Alice");
        replica.publishLocalChange(ConitType.JOIN, "server-1");

        String status = replica.status();
        assertNotNull(status);
        assertTrue(status.contains("server-1"));
        assertTrue(status.contains("v1"));
        assertTrue(status.contains("Alice"));
    }
}
// AI-GENERATED-END