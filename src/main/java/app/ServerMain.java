package app;

import clock.VectorClock;
import replication.ReplicaManager;
import rpc.Codec;
import rpc.jms.JmsReplicationChannel;
import rpc.replication.ReplicationDispatcher;
import rpc.replication.ReplicationProxy;
import rpc.server.GameServiceDispatcher;
import rpc.jms.JmsConnection;
import rpc.jms.JmsListenerFactory;
import rpc.jms.JmsRpcServer;
import server.ClassicRules;
import server.Game;
import server.GameServiceImpl;
import server.ListenerRegistry;
import server.Notifier;

/**
 * Startet den Server hinter dem Message Broker. Die Spiellogik wird unverändert
 * wie in der lokalen Version aufgebaut; nur Factory und Transport sind JMS.
 *
 * <p>Aufruf: java app.ServerMain <serverName> [brokerUrl] [minDelayMs] [maxDelayMs]  (Standard: tcp://localhost:61616)
 */
public final class ServerMain {

    private static final String DEFAULT_BROKER = "tcp://localhost:61616";

    static void main(String[] args) {
        if (args.length < 1) {
            System.err.println("Usage: ServerMain <serverName> [brokerUrl] [minDelayMs] [maxDelayMs]");
            System.exit(1);
            return;
        }
        String serverName = args[0];                                   // z.B. server-alice
        String brokerUrl = args.length > 1 ? args[1] : DEFAULT_BROKER;
        long minDelay = args.length > 2 ? Long.parseLong(args[2]) : 0;
        long maxDelay = args.length > 3 ? Long.parseLong(args[3]) : 3000;
        String requestQueue = JmsConnection.requestQueueFor(serverName);

        //Codec und EINE Server-Uhr
        Codec codec = new Codec();
        VectorClock serverClock = new VectorClock(serverName);

        //Transport für Notifications an die Clients (eigener Name, nicht "server")
        JmsConnection notifierConnection;
        try {
            notifierConnection = new JmsConnection(brokerUrl, serverName, serverClock, codec);
        } catch (RuntimeException e) {
            System.err.println("Cannot reach broker at " + brokerUrl + " (" + e.getMessage() + ")");
            System.exit(1);
            return;
        }

        //Das Replikat: Ein Game-Objekt für C-S und S-S
        Game game = new Game(3, new ClassicRules());
        ReplicaManager replica = new ReplicaManager(serverName, game);

        //C-S: Anwendung
        ListenerRegistry registry = new ListenerRegistry();
        Notifier notifier = new Notifier(registry);
        JmsListenerFactory factory = new JmsListenerFactory(notifierConnection);
        GameServiceImpl service = new GameServiceImpl(game, registry, notifier, factory);

        //beide Richtungen verbinden
        service.setReplica(replica);          // lokale Änderung -> Conit verschicken
        replica.setChangeListener(service);   // fremde Conit -> Rückrufe an den eigenen Client

        //C-S: Skeleton und Server
        GameServiceDispatcher dispatcher = new GameServiceDispatcher(service, codec);
        JmsRpcServer server = new JmsRpcServer(brokerUrl, requestQueue, dispatcher, serverClock, codec, notifierConnection);

        //S-S: Replikat, Transport, Stub und Skeleton
        JmsReplicationChannel replChannel =
                new JmsReplicationChannel(brokerUrl, serverName, codec, minDelay, maxDelay);
        replica.setPeers(new ReplicationProxy(replChannel));
        replChannel.start(new ReplicationDispatcher(replica, codec));

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            replica.stop();
            server.stop();
            replChannel.close();
            notifierConnection.close();
        }));

        server.start();
        System.out.println("[" + serverName + "] connected to " + brokerUrl + ", listening on " + requestQueue);
        replica.start();   // hello an die anderen Server
        //JMS-Threads halten die JVM am Leben.

        System.out.println("Befehle: state | bye");
        try (java.util.Scanner in = new java.util.Scanner(System.in)) {
            while (in.hasNextLine()) {
                String cmd = in.nextLine().trim().toLowerCase();
                switch (cmd) {
                    case "state" -> System.out.println(replica.status());
                    case "bye" -> {
                        System.out.println("[" + serverName + "] melde mich ab ...");
                        System.exit(0);          // löst den Shutdown-Hook aus: bye, dann alles schließen
                    }
                    case "" -> { }
                    default -> System.out.println("Unbekannt. Befehle: state | bye");
                }
            }
        }
    }
}