package replication;

import clock.VectorClock;
import common.dtos.GameState;
import common.dtos.Player;
import common.enums.GamePhase;
import server.Game;

import java.util.HashMap;
import java.util.Map;

public class ReplicaManager implements ReplicationService{

    public static final String CONIT_ID = "rps-game";

    private final String serverName;
    private final Game game;
    private final VectorClock clock;        //Uhr für die Server-Server Strecke

    private ReplicationService peers;       //Proxy an die anderen Server
    private long version = 0;               //zuletzt angewendete Version
    private String primary;                 //aktueller Primary (Servername)

    private ReplicaChangeListener changeListener;
    private final Map<String, String> playerServers = new HashMap<>();

    public ReplicaManager(String serverName, Game game) {
        if (serverName == null || serverName.isBlank() || game == null) {
            throw new IllegalArgumentException("serverName or game missing");
        }
        this.serverName = serverName;
        this.game = game;
        this.clock = new VectorClock(serverName);
        this.primary = serverName;          //wer allein startet, ist zunächst Primary
    }

    public synchronized void registerLocalPlayer(String playerName) {
        playerServers.put(playerName, serverName);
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
                Map.copyOf(playerServers), clock.snapshot(), type, game.exportState());
        if (peers != null) {
            peers.update(conit);
        }
        System.out.printf("[%s] SEND conit v%d %s primary=%s VC %s%n",
                serverName, version, type, primary, conit.vectorClock());
        return conit;
    }

    /**Liefert den Server des Spielers, welcher nach dem aktuellen Zustand am Zug ist */
    public synchronized String nextPrimary() {
        ReplicaState s = game.exportState();
        if (s.phase() != GamePhase.RUNNING || s.players().size() < 2) {
            return primary;                                   //vor Start / nach Ende: bleibt
        }
        Player starter = s.players().get((s.currentRound() - 1) % 2);
        Player other = s.players().get(s.currentRound() % 2);
        Player next;
        if (s.pendingMoves().isEmpty()) {
            next = starter;                                   // Runde beginnt
        } else if (s.pendingMoves().containsKey(starter.name())) {
            next = other;                                     // Beginner hat gezogen
        } else {
            next = starter;                                   // (Sonderfall) nur der andere hat gezogen
        }
        return playerServers.getOrDefault(next.name(), primary);
    }


    //empfangende Seite (S-S-Contract)


    @Override
    public void hello(String otherServer) {
        System.out.printf("[%s] hello von %s%n", serverName, otherServer);
    }

    @Override
    public void syncState(String targetServer, ConitDTO conit) {

    }

    @Override
    public synchronized void update(ConitDTO conit) {
        if (conit.version() <= version) {
            System.out.printf("[%s] update v%d ignoriert (habe schon v%d)%n", serverName, conit.version(), version);
            return;
        }
        GameState before = game.snapshot();
        game.importState(conit.state());
        version = conit.version();
        primary = conit.primary();
        playerServers.putAll(conit.playerServers());
        clock.merge(conit.vectorClock());
        GameState after = game.snapshot();

        System.out.printf("[%s] APPLY v%d %s von %s, primary=%s, VC %s%n",
                serverName, version, conit.type(), conit.origin(), primary, clock.snapshot());

        if (changeListener != null) {
            changeListener.onRemoteChange(before, after);
        }
    }

    @Override
    public void bye(String otherServer) {
        System.out.printf("[%s] bye von %s%n", serverName, otherServer);
    }

    /**Beim Serverstart: den anderen Servern melden, dass man existiert. */
    public void start() {
        if (peers != null) peers.hello(serverName);
    }

    /**Beim Herunterfahren abmelden. */
    public void stop() {
        if (peers != null) peers.bye(serverName);
    }

    public void setChangeListener(ReplicaChangeListener changeListener) {
        this.changeListener = changeListener;
    }

    public synchronized String currentPrimary() {
        return primary;
    }
}
