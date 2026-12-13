package org.peekaboot.testingapp.integration;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.locks.LockSupport;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.GenericContainer;
import tools.jackson.databind.JsonNode;

/** Reads what a Mailpit container received, through its HTTP API. */
final class Mailpit {

    private static final Duration DELIVERY_TIMEOUT = Duration.ofSeconds(15);

    private Mailpit() {}

    /**
     * The subjects of every message sent to {@code address}, once {@code awaitedSubject} is among
     * them. Waits for that subject rather than for any mail, since an earlier mail to the same
     * address would otherwise answer first. Answers what arrived after {@link #DELIVERY_TIMEOUT},
     * so the caller's assertion names what was missing.
     */
    static List<String> messagesTo(GenericContainer<?> mailpit, String address, String awaitedSubject) {
        RestClient api = RestClient.create(
                "http://" + mailpit.getHost() + ":" + mailpit.getMappedPort(MessagingContainers.MAILPIT_API_PORT));
        long deadline = System.nanoTime() + DELIVERY_TIMEOUT.toNanos();
        List<String> subjects = subjectsTo(api, address);
        while (!subjects.contains(awaitedSubject) && System.nanoTime() < deadline) {
            LockSupport.parkNanos(PeekabootApi.POLL_INTERVAL.toNanos());
            subjects = subjectsTo(api, address);
        }
        return subjects;
    }

    private static List<String> subjectsTo(RestClient api, String address) {
        JsonNode listing = PeekabootApi.readJson(
                api.get().uri("/api/v1/messages").retrieve().body(String.class));
        return listing.path("messages")
                .valueStream()
                .filter(message -> message.path("To")
                        .valueStream()
                        .anyMatch(to -> address.equals(to.path("Address").asString(""))))
                .map(message -> message.path("Subject").asString(""))
                .toList();
    }
}
