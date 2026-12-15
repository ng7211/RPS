// AI-GENERATED-START: JUnit 5 Tests für Hold-Back-Buffer, Merge-Join und VectorClock-Vergleich - 15.12.2026
package replication;

import common.dtos.GameState;
import common.dtos.Player;
import common.dtos.RoundResult;
import common.enums.FinishReason;
import common.enums.GamePhase;
import common.enums.Move;
import common.enums.Outcome;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import server.ClassicRules;
import server.Game;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

public class ReplicaHoldBackAndMergeTest {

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

    @BeforeEach
    void setUp() {
        game = new Game(2, new ClassicRules());
        replica = new ReplicaManager("server-1", game);
        alice = new Player(1, "Alice");
        bob = new Player(2, "Bob");
    }

    private ConitDTO moveConit(long version, String origin, String primary,
                               Map<String, String> playerServers, Map<String, Integer> vc,
                               ReplicaState state) {
        return new ConitDTO(ReplicaManager.CONIT_ID, version, origin, primary,
                playerServers, vc, ConitType.MOVE, state);
    }

    private ConitDTO joinConit(long version, String origin, String primary,
                               Map<String, String> playerServers, Map<String, Integer> vc,
                               ReplicaState state) {
        return new ConitDTO(ReplicaManager.CONIT_ID, version, origin, primary,
                playerServers, vc, ConitType.JOIN, state);
    }

    private ReplicaState stateWithPlayers(List<Player> players, Map<String, Integer> scores, GamePhase phase) {
        return new ReplicaState(players, Map.of(), scores, List.of(), phase, 1, null, FinishReason.NONE);
    }

    // ---------------------------------------------------------
    // 1. Hold-Back-Buffer, Lückenschluss & Duplikate
    // ---------------------------------------------------------

    @Test
    void testHoldBackHaeltZuFrueheConitsZurueckUndGibtSieBeiLueckenschlussInReihenfolgeFrei() {
        RecordingChangeListener listener = new RecordingChangeListener();
        replica.setChangeListener(listener);

        ReplicaState stateV1 = stateWithPlayers(List.of(alice, bob), Map.of("Alice", 0, "Bob", 0), GamePhase.RUNNING);
        ReplicaState stateV2 = new ReplicaState(
                List.of(alice, bob), Map.of("Alice", Move.ROCK), Map.of("Alice", 0, "Bob", 0),
                List.of(), GamePhase.RUNNING, 1, null, FinishReason.NONE
        );
        RoundResult r1 = new RoundResult(1, alice, Move.ROCK, bob, Move.SCISSORS, Outcome.WINNERPLAYER1);
        ReplicaState stateV3 = new ReplicaState(
                List.of(alice, bob), Map.of(), Map.of("Alice", 1, "Bob", 0),
                List.of(r1), GamePhase.RUNNING, 2, null, FinishReason.NONE
        );

        Map<String, String> servers = Map.of("Alice", "server-1", "Bob", "server-2");

        // v3 und v2 kommen vor v1 an -> müssen beide im Hold-Back landen, game bleibt unverändert
        replica.update(moveConit(3L, "server-2", "server-2", servers, Map.of("server-2", 3), stateV3));
        replica.update(moveConit(2L, "server-1", "server-2", servers, Map.of("server-1", 1, "server-2", 2), stateV2));

        assertEquals(0L, replica.version(), "Version darf vor v1 nicht steigen");
        assertEquals(GamePhase.WAITING, game.snapshot().gamePhase());
        assertEquals(0, listener.count());

        // Doppeltes v2 im Hold-Back wird verworfen und darf beim Freigeben nicht doppelt angewendet werden
        replica.update(moveConit(2L, "server-1", "server-2", servers, Map.of("server-1", 1, "server-2", 2), stateV2));

        // Jetzt kommt v1 -> schließt Lücke, wendet v1, v2 und v3 nacheinander an
        replica.update(moveConit(1L, "server-2", "server-1", servers, Map.of("server-2", 1), stateV1));

        assertEquals(3L, replica.version());
        assertEquals("server-2", replica.currentPrimary());
        assertEquals(2, game.snapshot().currentRound());
        assertEquals(1, game.snapshot().player1Score());
        assertEquals(3, listener.count(), "v1, v2 und v3 müssen je genau einmal angewendet worden sein");
        assertEquals(stateV1.phase(), listener.afters.get(0).gamePhase());
        assertEquals(2, listener.afters.get(2).currentRound());
    }

    @Test
    void testVeralteteOderBereitsAngewendeteVersionWirdVerworfen() {
        RecordingChangeListener listener = new RecordingChangeListener();
        replica.setChangeListener(listener);

        ReplicaState stateV1 = stateWithPlayers(List.of(alice, bob), Map.of("Alice", 0, "Bob", 0), GamePhase.RUNNING);
        replica.update(moveConit(1L, "server-2", "server-2",
                Map.of("Alice", "server-1", "Bob", "server-2"), Map.of("server-2", 1), stateV1));
        assertEquals(1L, replica.version());
        assertEquals(1, listener.count());

        // Gleiche Version (v1) und ältere Version (v0) verwerfen
        replica.update(moveConit(1L, "server-2", "server-1",
                Map.of("Alice", "server-1", "Bob", "server-2"), Map.of("server-2", 5), stateV1));
        replica.update(moveConit(0L, "server-2", "server-1",
                Map.of("Alice", "server-1", "Bob", "server-2"), Map.of("server-2", 9),
                stateWithPlayers(List.of(), Map.of(), GamePhase.WAITING)));

        assertEquals(1L, replica.version());
        assertEquals("server-2", replica.currentPrimary());
        assertEquals(1, listener.count());
    }

    // ---------------------------------------------------------
    // 2. Nebenläufige JOINs & mergeJoin
    // ---------------------------------------------------------

    @Test
    void testNebenlaeufigeJoinsVereinigenSpielerDeterministischNachIdUndStartenSpiel() {
        Game game2 = new Game(2, new ClassicRules());
        ReplicaManager replica2 = new ReplicaManager("server-2", game2);

        RecordingChangeListener listener1 = new RecordingChangeListener();
        RecordingChangeListener listener2 = new RecordingChangeListener();
        replica.setChangeListener(listener1);
        replica2.setChangeListener(listener2);

        // server-1 registriert Alice (ID 1), server-2 registriert Bob (ID 2) jeweils lokal
        game.addPlayer(alice);
        replica.registerLocalPlayer("Alice");
        ConitDTO joinAlice = replica.publishLocalChange(ConitType.JOIN, "server-1");

        game2.addPlayer(bob);
        replica2.registerLocalPlayer("Bob");
        ConitDTO joinBob = replica2.publishLocalChange(ConitType.JOIN, "server-2");

        // Beide haben jeweils Version 1; jeweils fremden JOIN-Conit empfangen
        replica.update(joinBob);
        replica2.update(joinAlice);

        // Beide müssen dieselbe nach ID sortierte Spielerliste [Alice, Bob], RUNNING und denselben Primary haben
        GameState snap1 = game.snapshot();
        GameState snap2 = game2.snapshot();

        assertEquals(List.of(alice, bob), snap1.players());
        assertEquals(List.of(alice, bob), snap2.players());
        assertEquals(GamePhase.RUNNING, snap1.gamePhase());
        assertEquals(GamePhase.RUNNING, snap2.gamePhase());
        assertEquals(1, snap1.currentRound());
        assertEquals(1, snap2.currentRound());
        assertEquals(0, snap1.player1Score());
        assertEquals(0, snap1.player2Score());

        // Starter in Runde 1 ist Spieler 0 (Alice -> server-1) auf beiden Replikaten
        assertEquals("server-1", replica.currentPrimary());
        assertEquals("server-1", replica2.currentPrimary());
        assertEquals(1L, replica.version());
        assertEquals(1L, replica2.version());

        assertEquals(1, listener1.count());
        assertEquals(GamePhase.WAITING, listener1.befores.getFirst().gamePhase());
        assertEquals(GamePhase.RUNNING, listener1.afters.getFirst().gamePhase());
        assertEquals(1, listener2.count());
    }

    @Test
    void testMergeJoinIgnoriertBereitsBekannteSpielerOhneChangeListenerAufruf() {
        RecordingChangeListener listener = new RecordingChangeListener();
        replica.setChangeListener(listener);

        game.addPlayer(alice);
        replica.registerLocalPlayer("Alice");
        replica.publishLocalChange(ConitType.JOIN, "server-1"); // version = 1

        // Fremder JOIN-Conit mit v1, der bereits denselben Spieler Alice enthält
        ConitDTO duplicatePlayerJoin = joinConit(
                1L, "server-2", "server-2",
                Map.of("Alice", "server-1"),
                Map.of("server-2", 1),
                stateWithPlayers(List.of(alice), Map.of("Alice", 0), GamePhase.WAITING)
        );

        replica.update(duplicatePlayerJoin);

        assertEquals(0, listener.count(), "Bei unveränderter Spielermenge darf onRemoteChange nicht feuern");
        assertEquals("server-1", replica.currentPrimary(), "Primary darf bei unveränderter Spielermenge nicht wechseln");
    }

    @Test
    void testEigenerJoinConitMitGleicherVersionWirdNichtAlsRemoteMergeBehandelt() {
        RecordingChangeListener listener = new RecordingChangeListener();
        replica.setChangeListener(listener);

        game.addPlayer(alice);
        replica.registerLocalPlayer("Alice");
        ConitDTO ownJoin = replica.publishLocalChange(ConitType.JOIN, "server-1");

        // Erneutes Eintreffen des eigenen JOIN-Conits (origin == serverName, version <= version)
        replica.update(ownJoin);

        assertEquals(0, listener.count());
        assertEquals(1L, replica.version());
    }

    // ---------------------------------------------------------
    // 3. Nebenläufigkeitserkennung über VectorClock
    // ---------------------------------------------------------

    @Test
    void testNebenlaeufigeUpdatesWerdenAngewendetUndAktualisierenLastConitVc() {
        RecordingChangeListener listener = new RecordingChangeListener();
        replica.setChangeListener(listener);

        ReplicaState s1 = stateWithPlayers(List.of(alice, bob), Map.of("Alice", 0, "Bob", 0), GamePhase.RUNNING);
        ReplicaState s2 = stateWithPlayers(List.of(alice, bob), Map.of("Alice", 0, "Bob", 1), GamePhase.RUNNING);
        Map<String, String> servers = Map.of("Alice", "server-1", "Bob", "server-2");

        // v1 von server-2 mit {server-2=1}
        replica.update(moveConit(1L, "server-2", "server-2", servers, Map.of("server-2", 1), s1));
        // v2 von server-1 mit {server-1=2} -> nebenläufig zu {server-2=1} (CONCURRENT)
        assertDoesNotThrow(() -> replica.update(
                moveConit(2L, "server-1", "server-1", servers, Map.of("server-1", 2), s2)
        ));

        assertEquals(2L, replica.version());
        assertEquals("server-1", replica.currentPrimary());
        assertEquals(2, listener.count());
    }
}
// AI-GENERATED-END