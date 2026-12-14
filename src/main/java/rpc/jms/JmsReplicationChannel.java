package rpc.jms;

import common.exceptions.ConnectionException;
import jakarta.jms.*;
import org.apache.activemq.ActiveMQConnectionFactory;
import org.apache.activemq.ScheduledMessage;
import rpc.Codec;
import rpc.Dispatcher;
import rpc.JsonRpcMessage;
import rpc.replication.ReplicationTransport;

import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

public class JmsReplicationChannel implements ReplicationTransport {

    public static final String TOPIC = "game.replication";
    public static final String QUEUE_PREFIX = "replica.";

    private final String serverName;
    private final Codec codec;
    private final long minDelayMs, maxDelayMs;

    private final Connection connection;
    private final Session sendSession;
    private final Session receiveSession;
    private final MessageProducer producer;
    private final Topic topic;
    private final Object sendLock = new Object();

    public JmsReplicationChannel(String brokerUrl, String serverName, Codec codec,
                                 long minDelayMs, long maxDelayMs) {
        if (minDelayMs < 0 || maxDelayMs < minDelayMs) throw new IllegalArgumentException("invalid delay range");
        this.serverName = serverName;
        this.codec = codec;
        this.minDelayMs = minDelayMs;
        this.maxDelayMs = maxDelayMs;
        try {
            connection = new ActiveMQConnectionFactory(brokerUrl).createConnection();
            sendSession = connection.createSession(false, Session.AUTO_ACKNOWLEDGE);
            receiveSession = connection.createSession(false, Session.AUTO_ACKNOWLEDGE);
            producer = sendSession.createProducer(null);
            topic = sendSession.createTopic(TOPIC);
        } catch (JMSException e) {
            throw new ConnectionException("Broker nicht erreichbar: " + brokerUrl, e);
        }
    }

    /**Listener registrieren und Verbindung starten. Wird vor dem ersten hello aufgerufen. */
    public void start(Dispatcher dispatcher) {
        try {
            //Topic: alles außer den eigenen Nachrichten
            MessageConsumer topicConsumer =
                    receiveSession.createConsumer(topic, "origin <> '" + serverName + "'");
            topicConsumer.setMessageListener(m -> onMessage(m, dispatcher));

            //eigene Queue: gezielte Nachrichten
            MessageConsumer queueConsumer =
                    receiveSession.createConsumer(receiveSession.createQueue(QUEUE_PREFIX + serverName));
            queueConsumer.setMessageListener(m -> onMessage(m, dispatcher));

            connection.start();
            System.out.printf("[%s] S-S: lausche auf %s und %s%s%n", serverName, TOPIC, QUEUE_PREFIX, serverName);
        } catch (JMSException e) {
            throw new ConnectionException("S-S-Listener konnte nicht starten", e);
        }
    }

    @Override
    public void broadcast(String method, Map<String, Object> params) {
        send(topic, method, params);
    }

    @Override
    public void sendTo(String targetServer, String method, Map<String, Object> params) {
        try {
            send(sendSession.createQueue(QUEUE_PREFIX + targetServer), method, params);
        } catch (JMSException e) {
            throw new ConnectionException("Queue für " + targetServer + " nicht verfügbar", e);
        }
    }

    private void send(Destination dest, String method, Map<String, Object> params) {
        try {
            String json = codec.encode(JsonRpcMessage.notification(method, codec.toNode(params)));
            long delay = minDelayMs == maxDelayMs ? minDelayMs
                    : ThreadLocalRandom.current().nextLong(minDelayMs, maxDelayMs + 1);
            synchronized (sendLock) {
                TextMessage msg = sendSession.createTextMessage(json);
                msg.setStringProperty("origin", serverName);
                if (delay > 0) msg.setLongProperty(ScheduledMessage.AMQ_SCHEDULED_DELAY, delay);
                producer.send(dest, msg);
            }
            System.out.printf("[%s] S-S SEND %s -> %s (delay %d ms)%n", serverName, method, dest, delay);
        } catch (JMSException e) {
            throw new ConnectionException("S-S-Senden fehlgeschlagen: " + method, e);
        }
    }

    private void onMessage(Message m, Dispatcher dispatcher) {
        try {
            JsonRpcMessage n = codec.decode(((TextMessage) m).getText());
            System.out.printf("[%s] S-S RECV %s von %s%n", serverName, n.method(), m.getStringProperty("origin"));
            dispatcher.dispatch(n.method(), n.params());
        } catch (Exception e) {
            //aus einem Listener darf nichts herausfliegen (sonst Redelivery)
            System.err.printf("[%s] S-S Fehler: %s%n", serverName, e);
        }
    }

    public void close() {
        try {
            connection.close();
        } catch (JMSException e) {
            System.err.printf("[%s] Fehler beim Schließen: %s%n", serverName, e);
        }
    }
}
