package org.peekaboot.testingapp.messaging;

import java.util.Properties;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.support.converter.RecordMessageConverter;
import org.springframework.kafka.support.converter.StringJacksonJsonMessageConverter;
import org.springframework.mail.javamail.JavaMailSenderImpl;

/**
 * The order pipeline's topics, its message conversion and its mail sender. The sender is declared
 * here rather than through {@code spring.mail.*}, so it sits behind the same switch as Kafka.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnMessaging
@EnableConfigurationProperties(MessagingProperties.class)
class MessagingConfiguration {

    @Bean
    NewTopic ordersPlaced() {

        return singlePartition(OrderTopics.ORDERS_PLACED);
    }

    @Bean
    NewTopic ordersPlacedDeadLetters() {

        return singlePartition(OrderTopics.ORDERS_PLACED_DLT);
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

        return TopicBuilder.name(name).partitions(1).replicas(1).build();
    }
}
