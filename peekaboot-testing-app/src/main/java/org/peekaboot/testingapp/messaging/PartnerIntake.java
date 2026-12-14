package org.peekaboot.testingapp.messaging;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.peekaboot.testingapp.inventory.InventoryRepository;
import org.peekaboot.testingapp.showcase.CurrentTrace;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;

/** Takes partner orders off the broker and tells whoever sent one which trace its consumption started. */
@Component
@ConditionalOnMessaging
public class PartnerIntake {

    private static final Logger log = LoggerFactory.getLogger(PartnerIntake.class);

    private static final Pattern RUN_KEY =
            Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    private static final Pattern SKU = Pattern.compile("[A-Z]+-[0-9]+");

    private final Map<String, CompletableFuture<String>> pendingReplies = new ConcurrentHashMap<>();
    private final InventoryRepository inventoryRepository;
    private final CurrentTrace currentTrace;

    public PartnerIntake(InventoryRepository inventoryRepository, CurrentTrace currentTrace) {

        this.inventoryRepository = inventoryRepository;
        this.currentTrace = currentTrace;
    }

    /** Completes with the trace id of the consumer that takes the partner order sent under {@code runKey}. */
    public CompletableFuture<String> expect(String runKey) {

        CompletableFuture<String> reply = new CompletableFuture<>();
        pendingReplies.put(runKey, reply);
        return reply;
    }

    /** Stops waiting for {@code runKey}'s reply, so a late one finds nobody to tell. */
    public void forget(String runKey) {

        pendingReplies.remove(runKey);
    }

    @KafkaListener(id = "partner-intake", topics = OrderTopics.PARTNER_ORDERS, groupId = "partner-intake")
    public void onPartnerOrder(@Header(KafkaHeaders.RECEIVED_KEY) String runKey, PartnerOrder order) {

        if (!RUN_KEY.matcher(runKey).matches()
                || order.sku() == null
                || !SKU.matcher(order.sku()).matches()) {
            log.warn("turned away a partner order without a well-formed run key and SKU");
            return;
        }
        log.info(
                "partner order {}: {} x {}, {} in stock",
                runKey,
                order.quantity(),
                order.sku(),
                inventoryRepository.stockLevel(order.sku()));
        CompletableFuture<String> reply = pendingReplies.get(runKey);
        if (reply != null) {
            currentTrace.id().ifPresent(reply::complete);
        }
    }
}
