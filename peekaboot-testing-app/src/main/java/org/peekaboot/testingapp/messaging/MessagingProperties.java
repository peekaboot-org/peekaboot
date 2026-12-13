package org.peekaboot.testingapp.messaging;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The order pipeline's sidecars and how long the app waits for them.
 *
 * @param enabled whether placed orders go to Kafka and confirmations to the mail server
 * @param mailUrl the SMTP server, {@code smtp://host:port}
 * @param mailTimeout the bound on connecting to, reading from and writing to the mail server
 * @param sendTimeout how long publishing a placed order waits for the broker's acknowledgement
 * @param partnerReplyTimeout how long a partner message waits for its consumer to report its trace
 */
@ConfigurationProperties("app.messaging")
public record MessagingProperties(
        boolean enabled, URI mailUrl, Duration mailTimeout, Duration sendTimeout, Duration partnerReplyTimeout) {}
