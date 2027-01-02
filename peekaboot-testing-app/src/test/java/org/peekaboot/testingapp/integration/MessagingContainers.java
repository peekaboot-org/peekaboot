package org.peekaboot.testingapp.integration;

import com.github.dockerjava.api.command.InspectContainerResponse;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.kafka.KafkaContainer;

/** The broker and the mail sink every messaging test runs against, on the images compose.yml names. */
public final class MessagingContainers {

    static final int SMTP_PORT = 1025;

    static final int MAILPIT_API_PORT = 8025;

    private MessagingContainers() {}

    public static KafkaContainer kafka() {
        return new MarkedStartKafka();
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

    /**
     * Runs the start script only once it is fully written. Testcontainers' own loop runs it as soon as the file exists,
     * which ends a broker on a busy machine with "Text file busy". Goes once a release has the fix:
     * https://github.com/testcontainers/testcontainers-java/pull/11957
     */
    private static final class MarkedStartKafka extends KafkaContainer {

        private static final String SCRIPT = "/tmp/testcontainers_start.sh";

        private static final String MARKER = SCRIPT + ".ready";

        MarkedStartKafka() {
            super(TestImages.KAFKA);
            withCommand("sh", "-c", "while [ ! -f " + MARKER + " ]; do sleep 0.1; done; " + SCRIPT);
        }

        @Override
        protected void containerIsStarting(InspectContainerResponse containerInfo) {
            super.containerIsStarting(containerInfo);
            copyFileToContainer(Transferable.of(""), MARKER);
        }
    }
}
