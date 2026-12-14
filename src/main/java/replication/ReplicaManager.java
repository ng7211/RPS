package replication;

import clock.VectorClock;
import server.Game;

public class ReplicaManager implements ReplicationService{

    public static final String CONIT_ID = "rps-game";

    private final String serverName;
    private final Game game;
    private final VectorClock clock;        //Uhr für die Server-Server Strecke

    private ReplicationService peers;       //Proxy an die anderen Server
    private long version = 0;               //zuletzt angewendete Version
    private String primary;                 //aktueller Primary (Servername)

    public ReplicaManager(String serverName, Game game) {
        if (serverName == null || serverName.isBlank() || game == null) {
            throw new IllegalArgumentException("serverName or game missing");
        }
        this.serverName = serverName;
        this.game = game;
        this.clock = new VectorClock(serverName);
        this.primary = serverName;          //wer allein startet, ist zunächst Primary
    }

    //Verbindung zu den anderen Servern setzen
    public void setPeers(ReplicationService peers) {
        this.peers = peers;
    }

    public synchronized boolean isPrimary() {
        return serverName.equals(primary);
    }

    public synchronized long version() {
        return version;
    }

    /**
     * Nach einer lokalen Änderung (JOIN/MOVE/LEAVE) aufrufen:
     * neue Version, Conit bauen und an alle anderen schicken.
     * nextPrimary bestimmt, wer danach am Zug ist.
     */
    public synchronized ConitDTO publishLocalChange(ConitType type, String nextPrimary) {
        if (type == null || nextPrimary == null || nextPrimary.isBlank()) {
            throw new IllegalArgumentException("type or nextPrimary missing");
        }
        version++;
        clock.tick();
        primary = nextPrimary;
        ConitDTO conit = new ConitDTO(CONIT_ID, version, serverName, primary,
                clock.snapshot(), type, game.exportState());
        if (peers != null) {
            peers.update(conit);
        }
        System.out.printf("[%s] SEND conit v%d %s primary=%s VC %s%n",
                serverName, version, type, primary, conit.vectorClock());
        return conit;
    }


    //empfangende Seite (S-S-Contract)


    @Override
    public void hello(String serverName) {

    }

    @Override
    public void syncState(ConitDTO conit) {

    }

    @Override
    public void update(ConitDTO conit) {

    }

    @Override
    public void bye(String serverName) {

    }
}
