package replication;

import java.util.Map;

/**
 * (Consistency Unit) das Datenobjekt, das zwischen den Replikaten
 * für Zustandsupdates verschickt wird. Granularität: ein ganzes Spiel
 * @param conitId Conit ist hier das Spiel (rps-game)
 * @param version fortlaufende Nummer, vom jeweiligen Primary vergeben
 * @param origin Server der die Änderung erzeugt hat
 * @param primary Server der nach dieser Änderung Primary ist (Übergabe in Conit)
 * @param vectorClock Vektor Zeitstempel des Absenders zwischen den Servern
 * @param type Art der Änderung
 * @param state vollständiger Zustand nach der Änderung (passive Replikation)
 */
public record ConitDTO(
        String conitId,
        long version,
        String origin,
        String primary,
        Map<String, String> playerServers,   // Spielername -> Server, an dem sein Client hängt
        Map<String, Integer> vectorClock,
        ConitType type,
        ReplicaState state) {
}
