package replication;

/**
 * Welche Änderung eine Consistency Unit transportiert
 */
public enum ConitType {
    JOIN,       //Spiel bei seinem lokalen Server beigetreten
    MOVE,       //Zug wurde angenommen
    LEAVE,      //Spieler hat das Spiel verlassen
    STATE_SYNC  //Vollständiger Zustand für einen neu hinzukommenden Server
}
