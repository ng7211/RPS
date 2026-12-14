package rpc.replication;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.NullNode;
import replication.ConitDTO;
import replication.ReplicationService;
import rpc.Codec;
import rpc.Dispatcher;
import rpc.RpcException;

/**
 * Server-Skeleton für den Server-Server-Contract: liest eine Notification und ruft
 * die passende Methode am lokalen ReplicaManager auf.
 */
public class ReplicationDispatcher implements Dispatcher {

    private final ReplicationService replica;
    private final Codec codec;

    public ReplicationDispatcher(ReplicationService replica, Codec codec) {
        if (replica == null || codec == null) throw new IllegalArgumentException("parameter is null");
        this.replica = replica;
        this.codec = codec;
    }

    @Override
    public JsonNode dispatch(String method, JsonNode params) {
        switch (method) {
            case "hello" -> replica.hello(codec.getParam(params, "serverName", String.class));
            case "syncState" -> replica.syncState(
                    codec.getParam(params, "targetServer", String.class),
                    codec.getParam(params, "conit", ConitDTO.class));
            case "update" -> replica.update(codec.getParam(params, "conit", ConitDTO.class));
            case "bye" -> replica.bye(codec.getParam(params, "serverName", String.class));
            default -> throw new RpcException(RpcException.METHOD_NOT_FOUND, "Unknown method: " + method);
        }
        return NullNode.getInstance();   //Notifications haben kein Ergebnis
    }
}
