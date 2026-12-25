package org.peekaboot.testingapp.shipping;

import static java.util.Objects.requireNonNull;

import java.math.BigDecimal;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.retry.RetryException;
import org.springframework.core.retry.RetryPolicy;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * Asks the shipping service what a parcel costs. A blank {@code app.shipping-service.url} means there
 * is none, and every parcel costs the flat rate.
 *
 * <p>The retries are the mistake the cart scenario shows, on purpose: they wait inside the visitor's
 * request, and the last failure is swallowed, so the page looks fine however dead the service is.
 */
@Component
public class ShippingRates {

    private static final Logger log = LoggerFactory.getLogger(ShippingRates.class);

    private static final BigDecimal FLAT_RATE = new BigDecimal("9.90");

    private final String url;
    private final RestClient restClient;
    private final RetryTemplate retries = new RetryTemplate(
            RetryPolicy.builder().maxRetries(3).delay(Duration.ofMillis(300)).build());

    public ShippingRates(RestClient.Builder restClientBuilder, @Value("${app.shipping-service.url:}") String url) {

        this.url = url;
        this.restClient = restClientBuilder.build();
    }

    public BigDecimal rateFor(int items) {

        if (url.isBlank()) {
            return FLAT_RATE;
        }
        try {
            return retries.execute(this::askService);
        } catch (RetryException e) {
            log.warn("no shipping rate for {} items, using the flat rate: {}", items, FLAT_RATE);
            return FLAT_RATE;
        }
    }

    /** Read as text: the client converts no {@code text/plain} answer to a number. */
    private BigDecimal askService() {

        String rate = requireNonNull(
                restClient.get().uri(url).retrieve().body(String.class), "the shipping service answered with no body");
        return new BigDecimal(rate.strip());
    }
}
