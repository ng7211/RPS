package replication;

/**
 * Server-Server-Contract. Wird von ReplicaManager (empfangende Seite) und
 * ReplicationProxy (sendende Seite) implementiert.
 */
public interface ReplicationService {
    //Server starter und bittet um den aktuellen Zustand
    void hello(String serverName);

    //Antwort auf hello: vollständiger Zustand für genau den neuen Server
    void syncState(String targetServer, ConitDTO conit);

    //Zustandsupdate vom Primary an alle anderen Replikate
    void update(ConitDTO conit);

    //Ein Server meldet sich ab
    void bye(String serverName);
}
