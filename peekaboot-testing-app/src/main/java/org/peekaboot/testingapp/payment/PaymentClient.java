package org.peekaboot.testingapp.payment;

import java.math.BigDecimal;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * Charges an order at the payment service. A blank {@code app.payment-service.url} means there is
 * none, and the charge is taken as made. Built from the auto-configured {@code RestClient.Builder},
 * like {@code ProfileClient}, for its observation instrumentation.
 */
@Component
public class PaymentClient {

    private static final Logger log = LoggerFactory.getLogger(PaymentClient.class);

    private final String url;
    private final RestClient restClient;

    public PaymentClient(RestClient.Builder restClientBuilder, @Value("${app.payment-service.url:}") String url) {

        this.url = url;
        this.restClient = restClientBuilder.build();
    }

    /** Returns the payment's reference, and throws when the service does not take the charge. */
    public String charge(String orderReference, BigDecimal amount) {

        String paymentReference = "PAY-" + UUID.randomUUID();
        if (!url.isBlank()) {
            restClient
                    .post()
                    .uri(url)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new Charge(paymentReference, orderReference, amount))
                    .retrieve()
                    .toBodilessEntity();
        }
        log.info("charged {} for order {} as {}", amount, orderReference, paymentReference);
        return paymentReference;
    }

    private record Charge(String paymentReference, String orderReference, BigDecimal amount) {}
}
