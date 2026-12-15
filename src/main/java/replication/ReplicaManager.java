package replication;

import clock.VectorClock;
import common.dtos.GameState;
import common.dtos.Player;
import common.enums.FinishReason;
import common.enums.GamePhase;
import server.Game;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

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

    private final TreeMap<Long, ConitDTO> holdBack = new TreeMap<>();   //zu früh angekommene Conits
    private Map<String, Integer> lastConitVc = Map.of();                 //VC der zuletzt angewendeten Conit

    private boolean stopped = false;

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

    public void setChangeListener(ReplicaChangeListener changeListener) {
        this.changeListener = changeListener;
    }

    public synchronized void registerLocalPlayer(String playerName) {
        playerServers.put(playerName, serverName);
    }

    /**Beim Serverstart: den anderen Servern melden, dass man existiert. */
    public void start() {
        if (peers != null) peers.hello(serverName);
    }

    /**Beim Herunterfahren abmelden. */
    public void stop() {
        if (stopped) return;
        stopped = true;
        if (peers != null) peers.bye(serverName);
    }

    public synchronized boolean isPrimary() {
        return serverName.equals(primary);
    }

    public synchronized long version() {
        return version;
    }

    public synchronized String currentPrimary() {
        return primary;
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

    /**Für die Demo: aktueller Zustand dieses Replikats. */
    public synchronized String status() {
        return String.format("[%s] v%d primary=%s players=%s wartend=%s VC %s%n    %s",
                serverName, version, primary, playerServers, holdBack.keySet(),
                clock.snapshot(), game.snapshot());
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

        lastConitVc = conit.vectorClock();

        if (peers != null) {
            peers.update(conit);
        }
        System.out.printf("[%s] SEND conit v%d %s primary=%s VC %s%n",
                serverName, version, type, primary, conit.vectorClock());
        return conit;
    }

    //empfangende Seite (S-S-Contract)

    @Override
    public void hello(String otherServer) {
        System.out.printf("[%s] hello von %s%n", serverName, otherServer);
        if (peers == null || game.exportState().players().isEmpty()) {
            return;                                    // nichts zu übertragen
        }
        clock.tick();
        ConitDTO sync = new ConitDTO(CONIT_ID, version, serverName, primary,
                Map.copyOf(playerServers), clock.snapshot(), ConitType.STATE_SYNC, game.exportState());
        peers.syncState(otherServer, sync);            // Queue des neuen Servers, nicht an alle
        System.out.printf("[%s] SEND syncState v%d an %s%n", serverName, version, otherServer);
    }

    @Override
    public void syncState(String targetServer, ConitDTO conit) {
        if (!serverName.equals(targetServer)) return;          // nicht für mich

        if (conit.version() > version) {
            holdBack.headMap(conit.version() + 1).clear();
            lastConitVc = Map.of();
            System.out.printf("[%s] SYNC auf v%d von %s%n", serverName, conit.version(), conit.origin());
            apply(conit);
            deliverReady();
        } else {
            // gleich weit oder weiter: evtl. kennt der andere Spieler, die ich nicht kenne
            mergeJoin(conit);
        }
    }

    @Override
    public synchronized void update(ConitDTO conit) {
        //Gleichzeitige Joins: nicht verwerfen, sondern Spielerlisten vereinigen
        if (conit.type() == ConitType.JOIN && conit.version() <= version
                && !conit.origin().equals(serverName)) {
            mergeJoin(conit);
            return;
        }

        long v = conit.version();
        if (v <= version || holdBack.containsKey(v)) {
            System.out.printf("[%s] DROP v%d (veraltet/doppelt, habe v%d)%n", serverName, v, version);
            return;
        }
        if (v > version + 1) {
            holdBack.put(v, conit);
            System.out.printf("[%s] HOLD v%d (erwarte v%d) wartend=%s%n",
                    serverName, v, version + 1, holdBack.keySet());
            return;
        }
        apply(conit);                                   //genau die nächste Version
        deliverReady();
    }

    @Override
    public void bye(String otherServer) {
        System.out.printf("[%s] bye von %s%n", serverName, otherServer);

        GameState before = game.snapshot();
        boolean changed = false;
        for (Player p : before.players()) {
            if (otherServer.equals(playerServers.get(p.name()))) {
                game.removePlayer(p);                  //läuft das Spiel, gewinnt der Gegner
                changed = true;
                System.out.printf("[%s] Spieler %s war an %s -> entfernt%n", serverName, p.name(), otherServer);
            }
        }
        playerServers.values().removeIf(otherServer::equals);
        if (otherServer.equals(primary)) {
            primary = serverName;                      // Rolle des Primary übernehmen
        }

        if (changed && changeListener != null) {
            changeListener.onRemoteChange(before, game.snapshot());   //z.B. onGameFinished an den eigenen Client
        }
    }

    /** Wartende Conits der Reihe nach ausliefern, solange die nächste Version vorliegt. */
    private void deliverReady() {
        while (holdBack.containsKey(version + 1)) {     //Lücke geschlossen? -> wartende ausliefern
            ConitDTO next = holdBack.remove(version + 1);
            System.out.printf("[%s] RELEASE v%d aus Hold-back%n", serverName, next.version());
            apply(next);
        }
    }

    private void apply(ConitDTO conit) {
        VectorClock.Order order = VectorClock.compare(conit.vectorClock(), lastConitVc);
        if (order == VectorClock.Order.CONCURRENT) {
            System.out.printf("[%s] WARNUNG v%d ist nebenläufig zu v%d: zwei Schreiber gleichzeitig!%n",
                    serverName, conit.version(), version);
        }

        GameState before = game.snapshot();
        game.importState(conit.state());
        version = conit.version();
        primary = conit.primary();
        playerServers.putAll(conit.playerServers());
        clock.merge(conit.vectorClock());
        lastConitVc = conit.vectorClock();
        GameState after = game.snapshot();

        System.out.printf("[%s] APPLY v%d %s von %s (%s zur vorherigen), primary=%s, VC %s%n",
                serverName, version, conit.type(), conit.origin(), order, primary, clock.snapshot());

        if (changeListener != null) {
            changeListener.onRemoteChange(before, after);
        }
    }

    /**
     * Konfliktauflösung für nebenläufige JOINs: Vereinigung der Spieler, deterministisch nach ID sortiert.
     * Jeder Server kommt so unabhängig zum selben Zustand (strong eventual consistency).
     * Annahme: vor zwei Spielern gibt es noch keine Züge, der Zustand ist also "frisch".
     */
    private void mergeJoin(ConitDTO conit) {
        if (game.exportState().phase() != GamePhase.WAITING) {
            System.out.printf("[%s] JOIN/SYNC v%d ignoriert: Spiel läuft schon%n", serverName, conit.version());
            return;
        }

        ReplicaState mine = game.exportState();
        TreeMap<Integer, Player> union = new TreeMap<>();   // sortiert nach Spieler-ID
        mine.players().forEach(p -> union.put(p.ID(), p));
        conit.state().players().forEach(p -> union.put(p.ID(), p));
        playerServers.putAll(conit.playerServers());

        if (union.size() == mine.players().size()) {
            System.out.printf("[%s] JOIN v%d bereits bekannt, nichts zu tun%n", serverName, conit.version());
            return;
        }

        List<Player> players = List.copyOf(union.values());
        Map<String, Integer> scores = new HashMap<>();
        players.forEach(p -> scores.put(p.name(), 0));
        ReplicaState merged = new ReplicaState(players, Map.of(), scores, java.util.List.of(),
                players.size() >= 2 ? GamePhase.RUNNING : GamePhase.WAITING,
                1, null, FinishReason.NONE);

        GameState before = game.snapshot();
        game.importState(merged);
        version = Math.max(version, conit.version());
        clock.merge(conit.vectorClock());
        lastConitVc = clock.snapshot();
        primary = nextPrimary();                 // beide Server berechnen denselben Beginner
        GameState after = game.snapshot();

        System.out.printf("[%s] MERGE JOIN v%d von %s -> players=%s primary=%s%n",
                serverName, conit.version(), conit.origin(), players, primary);

        if (changeListener != null) {
            changeListener.onRemoteChange(before, after);
        }
    }

}