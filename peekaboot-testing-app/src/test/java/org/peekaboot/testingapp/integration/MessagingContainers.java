package org.peekaboot.testingapp.integration;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.kafka.KafkaContainer;

/** The broker and the mail sink every messaging test runs against, on the images compose.yml names. */
public final class MessagingContainers {

    private static final int SMTP_PORT = 1025;

    static final int MAILPIT_API_PORT = 8025;

    private MessagingContainers() {}

    public static KafkaContainer kafka() {
        return new KafkaContainer(TestImages.KAFKA);
    }

    public static GenericContainer<?> mailpit() {
        return new GenericContainer<>(TestImages.MAILPIT)
                .withExposedPorts(SMTP_PORT, MAILPIT_API_PORT)
                .waitingFor(Wait.forHttp("/api/v1/info").forPort(MAILPIT_API_PORT));
    }

    /** The {@code app.messaging.mail-url} that sends to {@code mailpit}. */
    public static String mailUrl(GenericContainer<?> mailpit) {
        return "smtp://" + mailpit.getHost() + ":" + smtpPort(mailpit);
    }

    static int smtpPort(GenericContainer<?> mailpit) {
        return mailpit.getMappedPort(SMTP_PORT);
    }
}
