package org.peekaboot.testingapp.controller;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.peekaboot.testingapp.messaging.ConditionalOnMessaging;
import org.peekaboot.testingapp.messaging.MessagingProperties;
import org.peekaboot.testingapp.messaging.OrderPublisher;
import org.peekaboot.testingapp.messaging.PartnerIntake;
import org.peekaboot.testingapp.messaging.PartnerSystem;
import org.peekaboot.testingapp.messaging.PoisonGate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@ConditionalOnMessaging
public class MessagingApi {

    private static final String PARTNER_ORDER = "{\"sku\":\"WIDGET-3\",\"quantity\":2}";

    private final OrderPublisher orderPublisher;
    private final PartnerSystem partnerSystem;
    private final PartnerIntake partnerIntake;
    private final PoisonGate poisonGate;
    private final long replyTimeoutMillis;

    public MessagingApi(
            OrderPublisher orderPublisher,
            PartnerSystem partnerSystem,
            PartnerIntake partnerIntake,
            PoisonGate poisonGate,
            MessagingProperties properties) {

        this.orderPublisher = orderPublisher;
        this.partnerSystem = partnerSystem;
        this.partnerIntake = partnerIntake;
        this.poisonGate = poisonGate;
        this.replyTimeoutMillis = properties.partnerReplyTimeout().toMillis();
    }

    /**
     * Sends a partner order without trace context and names the trace its consumer started. The traces
     * list can't tell one visitor's consumer trace from another's, so the answer waits for its own.
     */
    @PostMapping("/api/messages/partner")
    public PartnerReply partnerMessage() throws InterruptedException, ExecutionException {

        String runKey = UUID.randomUUID().toString();
        CompletableFuture<String> reply = partnerIntake.expect(runKey);
        try {
            partnerSystem.send(runKey, PARTNER_ORDER);
            // A timed get on this thread: orTimeout would start the JDK's delay scheduler with this webapp's class
            // loader.
            return new PartnerReply(reply.get(replyTimeoutMillis, TimeUnit.MILLISECONDS));
        } catch (TimeoutException timedOut) {
            throw new ResponseStatusException(
                    HttpStatus.GATEWAY_TIMEOUT, "no consumer took partner order " + runKey, timedOut);
        } finally {
            partnerIntake.forget(runKey);
        }
    }

    /**
     * Publishes an order the listener fails on, or answers 429 while the consumer still retries the last. It publishes
     * on the request thread, so every attempt and the dead-letter publish continue this request's trace.
     */
    @PostMapping("/api/messages/poison")
    public ResponseEntity<ProblemDetail> poisonMessage() {

        if (!poisonGate.tryAdmit()) {
            return ResponseEntity.of(ProblemDetail.forStatusAndDetail(
                            HttpStatus.TOO_MANY_REQUESTS,
                            poisonGate.heldByAnUnpublishedPoison()
                                    ? "The last poison message could not be published. Try again shortly."
                                    : "A poison message is still being retried. Try again in a few seconds."))
                    .build();
        }
        if (!orderPublisher.publish(PoisonGate.POISON)) {
            poisonGate.unpublished();
        }
        return ResponseEntity.accepted().build();
    }

    public record PartnerReply(String traceId) {}
}
