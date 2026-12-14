package rpc.replication;

import java.util.Map;

/**
 * Transport für den Server-Server-Contract. -> Zwei Wege: an alle, an einen
 */
public interface ReplicationTransport {

    //An alle anderen Server (Topic).
    void broadcast(String method, Map<String, Object> params);

    //An genau einen Server (dessen Queue).
    void sendTo(String targetServer, String method, Map<String, Object> params);
}
