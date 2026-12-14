// AI-GENERATED-START: JUnit 5 Tests für ReplicaManager, ReplicationService & Game State-Export/Import - 14.12.2026
package replication;

import common.dtos.GameState;
import common.dtos.Player;
import common.enums.FinishReason;
import common.enums.GamePhase;
import common.enums.Move;
import common.enums.Outcome;
import common.exceptions.AlreadyMovedException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import server.ClassicRules;
import server.Game;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

public class ReplicationTest {

    private static class RecordingPeers implements ReplicationService {
        final List<String> hellos = new ArrayList<>();
        final List<String> syncTargets = new ArrayList<>();
        final List<ConitDTO> syncedStates = new ArrayList<>();
        final List<ConitDTO> updates = new ArrayList<>();
        final List<String> byes = new ArrayList<>();
        RuntimeException updateExceptionToThrow = null;

        @Override
        public void hello(String serverName) {
            hellos.add(serverName);
        }

        @Override
        public void syncState(String targetServer, ConitDTO conit) {
            syncTargets.add(targetServer);
            syncedStates.add(conit);
        }

        @Override
        public void update(ConitDTO conit) {
            if (updateExceptionToThrow != null) {
                throw updateExceptionToThrow;
            }
            updates.add(conit);
        }

        @Override
        public void bye(String serverName) {
            byes.add(serverName);
        }
    }

    private Game game;
    private ReplicaManager manager;
    private Player alice;
    private Player bob;

    @BeforeEach
    void setUp() {
        game = new Game(2, new ClassicRules());
        manager = new ReplicaManager("server-1", game);
        alice = new Player(1, "Alice");
        bob = new Player(2, "Bob");
    }

    // ---------------------------------------------------------
    // 1. Konstruktor & Initialzustand
    // ---------------------------------------------------------

    @Test
    void testKonstruktorUngueltigeArgumente() {
        assertThrows(IllegalArgumentException.class, () -> new ReplicaManager(null, game));
        assertThrows(IllegalArgumentException.class, () -> new ReplicaManager("", game));
        assertThrows(IllegalArgumentException.class, () -> new ReplicaManager("   ", game));
        assertThrows(IllegalArgumentException.class, () -> new ReplicaManager("server-1", null));
        assertThrows(IllegalArgumentException.class, () -> new ReplicaManager(null, null));
    }

    @Test
    void testInitialerZustandIstPrimaryUndVersionNull() {
        assertTrue(manager.isPrimary(), "Alleine gestarteter ReplicaManager muss zunächst Primary sein");
        assertEquals(0L, manager.version(), "Initiale Version muss 0 sein");
    }

    // ---------------------------------------------------------
    // 2. publishLocalChange, start(), stop() & Peer-Interaktionen
    // ---------------------------------------------------------

    @Test
    void testPublishLocalChangeOhnePeers() {
        game.addPlayer(alice);
        ConitDTO conit = manager.publishLocalChange(ConitType.JOIN, "server-1");

        assertNotNull(conit);
        assertEquals(ReplicaManager.CONIT_ID, conit.conitId());
        assertEquals(1L, conit.version());
        assertEquals(1L, manager.version());
        assertEquals("server-1", conit.origin());
        assertEquals("server-1", conit.primary());
        assertTrue(manager.isPrimary());
        assertEquals(ConitType.JOIN, conit.type());
        assertEquals(1, conit.vectorClock().get("server-1"));
        assertNotNull(conit.state());
        assertEquals(GamePhase.WAITING, conit.state().phase());
    }

    @Test
    void testPublishLocalChangeMitPeersUndPrimaryUebergabe() {
        RecordingPeers peers = new RecordingPeers();
        manager.setPeers(peers);

        game.addPlayer(alice);
        game.addPlayer(bob);

        ConitDTO c1 = manager.publishLocalChange(ConitType.JOIN, "server-2");
        assertEquals(1L, c1.version());
        assertEquals("server-2", c1.primary());
        assertFalse(manager.isPrimary(), "Nach Übergabe von nextPrimary='server-2' darf server-1 nicht mehr Primary sein");
        assertEquals(1, peers.updates.size());
        assertEquals(c1, peers.updates.getFirst());

        ConitDTO c2 = manager.publishLocalChange(ConitType.MOVE, "server-1");
        assertEquals(2L, c2.version());
        assertEquals(2L, manager.version());
        assertEquals("server-1", c2.primary());
        assertTrue(manager.isPrimary());
        assertEquals(2, c2.vectorClock().get("server-1"));
        assertEquals(2, peers.updates.size());
    }

    @Test
    void testPublishLocalChangeVectorClockInConitIstSnapshot() {
        game.addPlayer(alice);
        ConitDTO first = manager.publishLocalChange(ConitType.JOIN, "server-1");
        int firstClockVal = first.vectorClock().get("server-1");

        game.addPlayer(bob);
        ConitDTO second = manager.publishLocalChange(ConitType.JOIN, "server-1");

        assertEquals(1, firstClockVal);
        assertEquals(2, second.vectorClock().get("server-1"));
        assertEquals(1, first.vectorClock().get("server-1"), "Frühere Conit-Clock darf durch spätere Ticks nicht verändert werden");
    }

    @Test
    void testPublishLocalChangeMitNullTypeOderNullNextPrimaryWirftException() {
        assertThrows(IllegalArgumentException.class, () -> manager.publishLocalChange(null, "server-1"));
        assertThrows(IllegalArgumentException.class, () -> manager.publishLocalChange(ConitType.JOIN, null));
        assertThrows(IllegalArgumentException.class, () -> manager.publishLocalChange(ConitType.JOIN, ""));
        assertThrows(IllegalArgumentException.class, () -> manager.publishLocalChange(ConitType.JOIN, "   "));
    }

    @Test
    void testSetPeersNullEntferntPeersSicher() {
        RecordingPeers peers = new RecordingPeers();
        manager.setPeers(peers);
        manager.publishLocalChange(ConitType.JOIN, "server-1");
        assertEquals(1, peers.updates.size());

        manager.setPeers(null);
        assertDoesNotThrow(() -> manager.publishLocalChange(ConitType.MOVE, "server-1"));
        assertEquals(1, peers.updates.size(), "Nach setPeers(null) dürfen keine weiteren Updates an alte Peers gehen");
    }

    @Test
    void testPublishLocalChangeWennPeersExceptionWerfen() {
        RecordingPeers peers = new RecordingPeers();
        peers.updateExceptionToThrow = new RuntimeException("Netzwerkfehler");
        manager.setPeers(peers);

        assertThrows(RuntimeException.class, () -> manager.publishLocalChange(ConitType.JOIN, "server-1"));
        assertEquals(0, peers.updates.size());
    }

    @Test
    void testStartUndStopOhnePeersMachenNichts() {
        assertDoesNotThrow(() -> manager.start());
        assertDoesNotThrow(() -> manager.stop());
    }

    @Test
    void testStartSendetHelloUndStopSendetByeAnPeers() {
        RecordingPeers peers = new RecordingPeers();
        manager.setPeers(peers);

        manager.start();
        assertEquals(List.of("server-1"), peers.hellos);
        assertTrue(peers.byes.isEmpty());

        manager.stop();
        assertEquals(List.of("server-1"), peers.byes);
    }

    @Test
    void testHelloSyncStateUpdateUndByeAufEmpfaenger() {
        game.addPlayer(alice);
        ConitDTO conit = manager.publishLocalChange(ConitType.JOIN, "server-1");

        assertDoesNotThrow(() -> manager.hello("server-2"));
        assertDoesNotThrow(() -> manager.syncState("server-2", conit));
        assertDoesNotThrow(() -> manager.update(conit));
        assertDoesNotThrow(() -> manager.bye("server-2"));
    }

    @Test
    void testUpdateMitNullConitWirftNullPointerException() {
        assertThrows(NullPointerException.class, () -> manager.update(null));
    }

    // ---------------------------------------------------------
    // 3. Game.exportState & Game.importState mit ReplicaState
    // ---------------------------------------------------------

    @Test
    void testExportAndImportStateInklusivePendingMovesUndScores() {
        game.addPlayer(alice);
        game.addPlayer(bob);

        // Runde 1: Alice ROCK, Bob SCISSORS -> Alice gewinnt Runde 1 (1:0, Runde 2)
        game.submitMove(alice, Move.ROCK);
        game.submitMove(bob, Move.SCISSORS);

        // Runde 2: Offener Zug von Alice (PAPER)
        game.submitMove(alice, Move.PAPER);

        ReplicaState exported = game.exportState();
        assertNotNull(exported);
        assertEquals(List.of(alice, bob), exported.players());
        assertEquals(GamePhase.RUNNING, exported.phase());
        assertEquals(2, exported.currentRound());
        assertEquals(1, exported.scores().get("Alice"));
        assertEquals(0, exported.scores().get("Bob"));
        assertEquals(Move.PAPER, exported.pendingMoves().get("Alice"));
        assertFalse(exported.pendingMoves().containsKey("Bob"));
        assertEquals(1, exported.history().size());
        assertNull(exported.winner());
        assertEquals(FinishReason.NONE, exported.finishReason());

        // In ein frisches Game importieren
        Game targetGame = new Game(2, new ClassicRules());
        targetGame.importState(exported);

        GameState targetSnap = targetGame.snapshot();
        assertEquals(GamePhase.RUNNING, targetSnap.gamePhase());
        assertEquals(2, targetSnap.currentRound());
        assertEquals(1, targetSnap.player1Score());
        assertEquals(0, targetSnap.player2Score());
        assertEquals(1, targetSnap.roundHistory().size());

        // Da Alice in Runde 2 schon PAPER gelegt hat, muss ein erneuter Zug von Alice AlreadyMovedException werfen
        assertThrows(AlreadyMovedException.class, () -> targetGame.submitMove(alice, Move.ROCK));

        // Bob vervollständigt Runde 2 mit ROCK -> Alice(PAPER) schlägt Bob(ROCK) -> Alice erreicht 2 Punkte -> FINISHED
        var round2 = targetGame.submitMove(bob, Move.ROCK);
        assertTrue(round2.isPresent());
        assertEquals(Outcome.WINNERPLAYER1, round2.get().outcome());
        assertTrue(targetGame.isFinished());
        assertEquals(alice, targetGame.snapshot().winner());
        assertEquals(FinishReason.SCORE, targetGame.snapshot().reasonForEnd());
    }

    @Test
    void testImportStateNullWirftException() {
        assertThrows(IllegalArgumentException.class, () -> game.importState(null));
    }

    @Test
    void testImportStateUeberschreibtVorherigenZustandVollstaendig() {
        game.addPlayer(alice);
        game.addPlayer(bob);
        game.submitMove(alice, Move.ROCK);
        game.submitMove(bob, Move.SCISSORS);

        ReplicaState waitingState = new ReplicaState(
                List.of(alice),
                Map.of(),
                Map.of("Alice", 0),
                List.of(),
                GamePhase.WAITING,
                1,
                null,
                FinishReason.NONE
        );

        game.importState(waitingState);
        GameState snap = game.snapshot();

        assertEquals(GamePhase.WAITING, snap.gamePhase());
        assertEquals(1, snap.currentRound());
        assertEquals(0, snap.player1Score());
        assertEquals(0, snap.player2Score());
        assertTrue(snap.roundHistory().isEmpty());
        assertEquals(List.of(alice), snap.players());
    }

    @Test
    void testImportStateFehlendeScoresFallenAufNullZurueck() {
        ReplicaState stateWithoutScores = new ReplicaState(
                List.of(alice, bob),
                new HashMap<>(),
                new HashMap<>(),
                new ArrayList<>(),
                GamePhase.RUNNING,
                1,
                null,
                FinishReason.NONE
        );

        assertDoesNotThrow(() -> game.importState(stateWithoutScores));
        GameState snap = game.snapshot();
        assertEquals(0, snap.player1Score());
        assertEquals(0, snap.player2Score());
    }
}
// AI-GENERATED-END