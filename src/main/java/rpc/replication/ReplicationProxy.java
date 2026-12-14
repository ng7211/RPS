package rpc.replication;

import replication.ConitDTO;
import replication.ReplicationService;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Client-Stub für den Server-Server-Contract. Schickt jede Methode als JSON-RPC-Notification
 */
public final class ReplicationProxy implements ReplicationService {

    private final ReplicationTransport transport;

    public ReplicationProxy(ReplicationTransport transport) {
        if (transport == null) throw new IllegalArgumentException("transport is null");
        this.transport = transport;
    }

    @Override
    public void hello(String serverName) {
        transport.broadcast("hello", params("serverName", serverName));
    }

    @Override
    public void syncState(String targetServer, ConitDTO conit) {
        transport.sendTo(targetServer, "syncState",
                params("targetServer", targetServer, "conit", conit));
    }

    @Override
    public void update(ConitDTO conit) {
        transport.broadcast("update", params("conit", conit));
    }

    @Override
    public void bye(String serverName) {
        transport.broadcast("bye", params("serverName", serverName));
    }

    private static Map<String, Object> params(Object... namesAndValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < namesAndValues.length; i += 2) {
            map.put((String) namesAndValues[i], namesAndValues[i + 1]);
        }
        return map;
    }
}
