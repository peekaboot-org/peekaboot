package org.peekaboot.testingapp.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.peekaboot.testingapp.integration.RefusedPort;
import org.peekaboot.testingapp.order.OrderedItem;
import org.peekaboot.testsupport.LogCapture;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSenderImpl;

class ConfirmationMailerTest {

    @Test
    void anUnreachableMailServerIsLoggedAndTheCallReturns() {
        try (RefusedPort refused = RefusedPort.bind();
                LogCapture logs = LogCapture.attach(ConfirmationMailer.class)) {
            ConfirmationMailer mailer = new ConfirmationMailer(mailSenderOn(refused.number()));
            long started = System.nanoTime();

            mailer.sendConfirmation(new OrderPlaced(7L, "PK-7", 1L, List.of(new OrderedItem("WIDGET-2", 1))));

            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(3));
            assertThat(logs.events()).singleElement().satisfies(event -> {
                assertThat(event.getLevel()).isEqualTo(Level.ERROR);
                assertThat(event.getFormattedMessage()).isEqualTo("could not mail the confirmation of order PK-7");
                assertThat(event.getThrowableProxy()).isNotNull();
                assertThat(event.getThrowableProxy().getClassName()).isEqualTo(MailSendException.class.getName());
            });
        }
    }

    @Test
    void theMailNamesEveryItemOfTheOrder() {
        List<SimpleMailMessage> sent = new ArrayList<>();
        ConfirmationMailer mailer = new ConfirmationMailer(new JavaMailSenderImpl() {
            @Override
            public void send(SimpleMailMessage mail) {
                sent.add(mail);
            }
        });

        mailer.sendConfirmation(new OrderPlaced(
                7L, "PK-7", 1L, List.of(new OrderedItem("WIDGET-1", 2), new OrderedItem("GADGET-1", 1))));

        assertThat(sent)
                .singleElement()
                .satisfies(mail ->
                        assertThat(mail.getText()).isEqualTo("We are packing 2 x WIDGET-1, 1 x GADGET-1 for you."));
    }

    /** The production sender, so the test runs against its timeouts. */
    private static JavaMailSenderImpl mailSenderOn(int port) {
        MessagingProperties properties = new MessagingProperties(
                true,
                URI.create("smtp://127.0.0.1:" + port),
                Duration.ofSeconds(2),
                Duration.ofSeconds(5),
                Duration.ofSeconds(5));
        return new MessagingConfiguration().confirmationMailSender(properties);
    }
}
