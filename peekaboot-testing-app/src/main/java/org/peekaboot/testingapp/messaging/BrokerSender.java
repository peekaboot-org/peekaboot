package org.peekaboot.testingapp.messaging;

import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** Sends a message as JSON and waits for the broker, so a failed send shows on the sending request's trace. */
@Component
@ConditionalOnMessaging
public class BrokerSender {

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final JsonMapper jsonMapper;
    private final long timeoutMillis;

    public BrokerSender(
            KafkaTemplate<String, String> kafkaTemplate, JsonMapper jsonMapper, MessagingProperties properties) {

        this.kafkaTemplate = kafkaTemplate;
        this.jsonMapper = jsonMapper;
        this.timeoutMillis = properties.sendTimeout().toMillis();
    }

    /** Returns why the broker did not acknowledge the message, or nothing when it did. */
    public Optional<Exception> send(String topic, String key, Object message) {

        String json = jsonMapper.writeValueAsString(message);
        try {
            kafkaTemplate.send(topic, key, json).get(timeoutMillis, TimeUnit.MILLISECONDS);
            return Optional.empty();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.of(e);
        } catch (ExecutionException | TimeoutException | RuntimeException e) {
            return Optional.of(e);
        }
    }
}
