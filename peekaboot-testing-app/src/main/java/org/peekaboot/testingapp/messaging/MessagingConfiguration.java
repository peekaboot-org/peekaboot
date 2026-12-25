package org.peekaboot.testingapp.messaging;

import java.time.Duration;
import java.time.InstantSource;
import java.util.Properties;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.config.TopicConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.ConsumerRecordRecoverer;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.converter.RecordMessageConverter;
import org.springframework.kafka.support.converter.StringJacksonJsonMessageConverter;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.util.backoff.FixedBackOff;

/**
 * The shop's topics, their message conversion and its mail sender. The sender is declared
 * here rather than through {@code spring.mail.*}, so it sits behind the same switch as Kafka.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnMessaging
@EnableConfigurationProperties(MessagingProperties.class)
class MessagingConfiguration {

    private static final Logger log = LoggerFactory.getLogger(MessagingConfiguration.class);

    private static final long MEBIBYTE = 1024 * 1024;

    @Bean
    NewTopic ordersPlaced() {

        return singlePartition(OrderTopics.ORDERS_PLACED);
    }

    @Bean
    NewTopic ordersPlacedDeadLetters() {

        return singlePartition(OrderTopics.ORDERS_PLACED_DLT);
    }

    @Bean
    NewTopic returnsRequested() {

        return singlePartition(OrderTopics.RETURNS_REQUESTED);
    }

    @Bean
    NewTopic returnsRequestedDeadLetters() {

        return singlePartition(OrderTopics.RETURNS_REQUESTED_DLT);
    }

    @Bean
    NewTopic partnerOrders() {

        return singlePartition(OrderTopics.PARTNER_ORDERS);
    }

    /** Records stay JSON strings on the wire, so a dead-lettered record keeps the bytes that failed. */
    @Bean
    RecordMessageConverter recordMessageConverter() {

        return new StringJacksonJsonMessageConverter();
    }

    @Bean
    PoisonGate poisonGate() {

        return new PoisonGate(InstantSource.system());
    }

    /** Three attempts 200 ms apart, short enough for the demo card's poll, then the record goes to its dead-letter topic. */
    @Bean
    CommonErrorHandler deadLetteringErrorHandler(KafkaTemplate<Object, Object> kafkaTemplate, PoisonGate poisonGate) {

        DeadLetterPublishingRecoverer deadLetters = new DeadLetterPublishingRecoverer(kafkaTemplate);
        // The container logs nothing at ERROR when it gives up on a record, so the dead-lettering says so itself.
        ConsumerRecordRecoverer logAndDeadLetter = (record, failure) -> {
            // Opened first, so whoever sees the dead-letter publish can already send the next poison.
            poisonGate.deadLettered(record.key());
            log.error("dead-lettering {} message {}", record.topic(), record.key(), failure);
            deadLetters.accept(record, failure);
        };
        return new DefaultErrorHandler(logAndDeadLetter, new FixedBackOff(200L, 2L));
    }

    @Bean
    JavaMailSenderImpl confirmationMailSender(MessagingProperties properties) {

        JavaMailSenderImpl sender = new JavaMailSenderImpl();
        sender.setHost(properties.mailUrl().getHost());
        sender.setPort(properties.mailUrl().getPort());
        String timeoutMillis = String.valueOf(properties.mailTimeout().toMillis());
        Properties javaMail = new Properties();
        // JavaMail waits forever by default; a dead mail server must not hold the listener thread.
        javaMail.setProperty("mail.smtp.connectiontimeout", timeoutMillis);
        javaMail.setProperty("mail.smtp.timeout", timeoutMillis);
        javaMail.setProperty("mail.smtp.writetimeout", timeoutMillis);
        sender.setJavaMailProperties(javaMail);
        return sender;
    }

    private static NewTopic singlePartition(String name) {

        // Visitors write at will to a broker without a volume; small segments, since retention spares the active one.
        return TopicBuilder.name(name)
                .partitions(1)
                .replicas(1)
                .config(
                        TopicConfig.RETENTION_MS_CONFIG,
                        String.valueOf(Duration.ofHours(1).toMillis()))
                .config(TopicConfig.RETENTION_BYTES_CONFIG, String.valueOf(50 * MEBIBYTE))
                .config(TopicConfig.SEGMENT_BYTES_CONFIG, String.valueOf(MEBIBYTE))
                .build();
    }
}
