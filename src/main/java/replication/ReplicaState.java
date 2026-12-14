package replication;

import common.dtos.Player;
import common.dtos.RoundResult;
import common.enums.FinishReason;
import common.enums.GamePhase;
import common.enums.Move;

import java.util.List;
import java.util.Map;

public record ReplicaState(
        List<Player> players,
        Map<String, Move> pendingMoves, //Spieler -> Zug der laufenden Runde
        Map<String, Integer> scores,
        List<RoundResult> history,
        GamePhase phase,
        int currentRound,
        Player winner,
        FinishReason finishReason) {
}
