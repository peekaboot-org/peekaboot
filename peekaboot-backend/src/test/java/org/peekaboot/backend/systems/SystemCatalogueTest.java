package org.peekaboot.backend.systems;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SystemCatalogueTest {

    private static final SystemKey ORDERS = SystemKey.sqlPool("orders-db");
    private static final SystemKey REDIS = SystemKey.store("redis", "10.0.0.5:6379");

    private final SystemCatalogue catalogue = SystemCatalogue.of(
            List.of(new DeclaredSystem(ORDERS, SystemDetails.empty().withPool("orders-db"))),
            Map.of(REDIS, SystemDetails.empty().withProduct("Redis")));

    @Test
    void aDeclaredSystemNoTraceTouchedIsListedAsDeclared() {
        assertThat(catalogue.entries())
                .filteredOn(entry -> entry.key().equals(ORDERS))
                .singleElement()
                .satisfies(entry -> assertThat(entry.declared()).isTrue());
        assertThat(catalogue.entries())
                .filteredOn(entry -> entry.key().equals(REDIS))
                .singleElement()
                .satisfies(entry -> assertThat(entry.declared()).isFalse());
    }

    @Test
    void aSystemBothDeclaredAndSeenKeepsTheDeclaredDetailsAndTakesWhatOnlyTheSpanSaid() {
        SystemCatalogue merged = SystemCatalogue.of(
                List.of(new DeclaredSystem(ORDERS, SystemDetails.empty().withPool("orders-db"))),
                Map.of(ORDERS, SystemDetails.empty().withPool("other").withDatabase("orders")));

        assertThat(merged.entries()).singleElement().satisfies(entry -> {
            assertThat(entry.details().pool()).isEqualTo("orders-db");
            assertThat(entry.details().database()).isEqualTo("orders");
            assertThat(entry.declared()).isTrue();
        });
    }

    @Test
    void keyNamedFindsTheSystemByItsFinalName() {
        assertThat(catalogue.keyNamed("ORDERS-db")).contains(ORDERS);
        assertThat(catalogue.keyNamed("Redis")).contains(REDIS);
        assertThat(catalogue.keyNamed("missing")).isEmpty();
        assertThat(catalogue.nameOf(ORDERS)).isEqualTo("orders-db");
        assertThat(catalogue.nameOf(SystemKey.mail("x:25"))).isNull();
    }
}
