// AI-GENERATED-START: Aktualisierte JUnit 5 Tests für ConitDTO mit playerServers (Codec & Jackson) - 14.12.2026
package replication;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import common.dtos.Player;
import common.dtos.RoundResult;
import common.enums.FinishReason;
import common.enums.GamePhase;
import common.enums.Move;
import common.enums.Outcome;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import rpc.Codec;
import rpc.JsonRpcMessage;
import rpc.RpcException;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

public class ConitCodecRoundtripTest {

    private Codec codec;
    private Player alice;
    private Player bob;

    @BeforeEach
    void setUp() {
        codec = new Codec();
        alice = new Player(1, "Alice");
        bob = new Player(2, "Bob");
    }

    private ConitDTO sampleConit() {
        RoundResult round1 = new RoundResult(
                1, alice, Move.ROCK, bob, Move.SCISSORS, Outcome.WINNERPLAYER1
        );
        ReplicaState state = new ReplicaState(
                List.of(alice, bob),
                Map.of("Alice", Move.PAPER),
                Map.of("Alice", 1, "Bob", 0),
                List.of(round1),
                GamePhase.RUNNING,
                2,
                null,
                FinishReason.NONE
        );
        return new ConitDTO(
                "rps-game",
                3L,
                "server-1",
                "server-2",
                Map.of("Alice", "server-1", "Bob", "server-2"),
                Map.of("server-1", 2, "server-2", 1),
                ConitType.MOVE,
                state
        );
    }

    @Test
    void testConitDtoNodeRoundtripMitMapsUndEnums() {
        ConitDTO original = sampleConit();

        JsonNode node = codec.toNode(original);
        assertNotNull(node);
        assertTrue(node.isObject());

        ConitDTO decoded = codec.fromNode(node, ConitDTO.class);

        assertEquals(original, decoded);
        assertEquals("rps-game", decoded.conitId());
        assertEquals(3L, decoded.version());
        assertEquals("server-1", decoded.origin());
        assertEquals("server-2", decoded.primary());
        assertEquals(Map.of("Alice", "server-1", "Bob", "server-2"), decoded.playerServers());
        assertEquals(ConitType.MOVE, decoded.type());
        assertEquals(Map.of("server-1", 2, "server-2", 1), decoded.vectorClock());

        ReplicaState decodedState = decoded.state();
        assertNotNull(decodedState);
        assertEquals(List.of(alice, bob), decodedState.players());
        assertEquals(Map.of("Alice", Move.PAPER), decodedState.pendingMoves());
        assertEquals(Map.of("Alice", 1, "Bob", 0), decodedState.scores());
        assertEquals(1, decodedState.history().size());
        assertEquals(Outcome.WINNERPLAYER1, decodedState.history().getFirst().outcome());
        assertEquals(GamePhase.RUNNING, decodedState.phase());
        assertEquals(2, decodedState.currentRound());
        assertNull(decodedState.winner());
        assertEquals(FinishReason.NONE, decodedState.finishReason());
    }

    @Test
    void testConitDtoVollerJsonTextRoundtripUeberJsonRpcMessage() {
        ConitDTO original = sampleConit();
        JsonNode params = codec.toNode(original);

        JsonRpcMessage outgoing = new JsonRpcMessage("replication.update", params, null, null, 42L);
        String jsonLine = codec.encode(outgoing);

        JsonRpcMessage incoming = codec.decode(jsonLine);
        ConitDTO decoded = codec.fromNode(incoming.params(), ConitDTO.class);

        assertEquals("replication.update", incoming.method());
        assertEquals(42L, incoming.id());
        assertEquals(original, decoded);
        assertEquals(Map.of("Alice", "server-1", "Bob", "server-2"), decoded.playerServers());
    }

    @Test
    void testConitDtoRoundtripMitLeerenMapsUndFinishedState() {
        Player winner = alice;
        ReplicaState finishedState = new ReplicaState(
                List.of(alice, bob),
                Map.of(),
                Map.of("Alice", 2, "Bob", 1),
                List.of(),
                GamePhase.FINISHED,
                3,
                winner,
                FinishReason.SCORE
        );
        ConitDTO original = new ConitDTO(
                "rps-game",
                7L,
                "server-2",
                "server-2",
                Map.of(),
                Map.of("server-2", 4),
                ConitType.STATE_SYNC,
                finishedState
        );

        JsonNode node = codec.toNode(original);
        ConitDTO decoded = codec.fromNode(node, ConitDTO.class);

        assertEquals(original, decoded);
        assertTrue(decoded.playerServers().isEmpty());
        assertTrue(decoded.state().pendingMoves().isEmpty());
        assertEquals(winner, decoded.state().winner());
        assertEquals(FinishReason.SCORE, decoded.state().finishReason());
        assertEquals(ConitType.STATE_SYNC, decoded.type());
    }

    @Test
    void testConitDtoFromNodeUngueltigerEnumWertWirftInvalidParams() {
        JsonNode invalidNode = codec.toNode(sampleConit());
        ((ObjectNode) invalidNode).put("type", "UNKNOWN_CONIT_TYPE");

        RpcException ex = assertThrows(RpcException.class, () -> codec.fromNode(invalidNode, ConitDTO.class));
        assertEquals(RpcException.INVALID_PARAMS, ex.getCode());
    }
}
// AI-GENERATED-END