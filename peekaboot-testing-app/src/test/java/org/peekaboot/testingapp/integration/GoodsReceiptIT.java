package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.peekaboot.testingapp.TestingApp;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;

/** The goods receipt page on the two real databases: what it books, and what a failed booking leaves behind. */
@StartsContainers
@SpringBootTest(
        classes = TestingApp.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.flyway.enabled=true", "spring.jpa.hibernate.ddl-auto=none"})
@ActiveProfiles("test")
class GoodsReceiptIT extends TestingAppITBase {

    private static final String SKU = "WIDGET-1";

    private static final String TOO_LONG_NOTE = "Two pallets from the Tuesday truck, one corner damaged";

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(TestImages.POSTGRES);

    @Container
    static final MySQLContainer MYSQL = new MySQLContainer(TestImages.MYSQL);

    @Autowired
    private JdbcClient orders;

    @Autowired
    @Qualifier("inventory")
    private JdbcClient inventory;

    @DynamicPropertySource
    static void databases(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("app.datasource.inventory.url", MYSQL::getJdbcUrl);
        registry.add("app.datasource.inventory.username", MYSQL::getUsername);
        registry.add("app.datasource.inventory.password", MYSQL::getPassword);
    }

    @BeforeEach
    void forgetEarlierReceipts() {
        orders.sql("DELETE FROM goods_receipt").update();
    }

    @Test
    void aReceiptRaisesTheStockAndIsListed() {
        int before = stockOf(SKU);

        ResponseEntity<String> received = receive(SKU, "24", "DN-2041");

        assertThat(received.getStatusCode()).isEqualTo(HttpStatus.FOUND);
        assertThat(received.getHeaders().getLocation())
                .hasPath("/goods-receipts")
                .hasParameter("via", TraceApiClient.traceIdOf(received.getHeaders()));
        assertThat(stockOf(SKU)).isEqualTo(before + 24);
        assertThat(api.get("/goods-receipts"))
                .contains(">DN-2041<", ">" + (before + 24) + "<")
                .doesNotContain("role=\"alert\"");
    }

    @Test
    void aNoteThatIsTooLongFailsAfterTheStockWasRaised() {
        int before = stockOf(SKU);

        ResponseEntity<String> failed = receive(SKU, "24", TOO_LONG_NOTE);

        assertThat(failed.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(failed.getBody())
                .contains("pk-error__status\">500<", "value too long for type character varying(40)");
        assertThat(stockOf(SKU)).isEqualTo(before + 24);
        assertThat(receiptCount()).isZero();
        assertThat(api.get("/goods-receipts")).contains(">" + (before + 24) + "<");

        JsonNode trace =
                traces.awaitTrace(TraceApiClient.traceIdOf(failed.getHeaders()), TraceApiClient.CONTAINER_ERROR_LOGGED);
        assertThat(TraceQueries.statementsOn(trace, "inventory-db"))
                .anySatisfy(sql -> assertThat(sql).startsWith("UPDATE stock"));
        assertThat(TraceQueries.statementsOn(trace, "orders-db"))
                .anySatisfy(sql -> assertThat(sql).startsWith("insert into goods_receipt"));
        JsonNode update = SpanTree.spanWithStatementContaining(trace, "UPDATE stock");
        JsonNode insert = SpanTree.spanWithStatementContaining(trace, "insert into goods_receipt");
        assertThat(update.path("exception").isObject()).isFalse();
        assertThat(insert.path("exception").isObject()).isTrue();
        assertThat(Instant.parse(update.path("startTime").asString()))
                .isBefore(Instant.parse(insert.path("startTime").asString()));
        assertThat(trace.path("summary").path("cause").path("spanId").asString())
                .isEqualTo(SpanTree.spanId(insert));
        assertThat(trace.path("data")
                        .path("logs")
                        .valueStream()
                        .map(log -> log.path("message").asString()))
                .contains(
                        "added 24 x WIDGET-1 to stock",
                        "HHH000247: ErrorCode: 0, SQLState: 22001",
                        "ERROR: value too long for type character varying(40)");
    }

    @Test
    void aSecondTryRaisesTheStockAgain() {
        int before = stockOf(SKU);

        receive(SKU, "24", TOO_LONG_NOTE);
        ResponseEntity<String> again = receive(SKU, "24", TOO_LONG_NOTE);

        assertThat(again.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(stockOf(SKU)).isEqualTo(before + 48);
        assertThat(receiptCount()).isZero();
    }

    @Test
    void aQuantityOfOneOrAThousandIsBooked() {
        int before = stockOf(SKU);

        assertThat(receive(SKU, "1", "").getStatusCode()).isEqualTo(HttpStatus.FOUND);
        assertThat(receive(SKU, "1000", "").getStatusCode()).isEqualTo(HttpStatus.FOUND);

        assertThat(stockOf(SKU)).isEqualTo(before + 1001);
    }

    @Test
    void aQuantityOutOfRangeIsShownOnTheForm() {
        int before = stockOf(SKU);

        for (String quantity : List.of("0", "1001", "-1", "", "many", "99999999999")) {
            ResponseEntity<String> refused = receive(SKU, quantity, "DN-2041");

            assertThat(refused.getStatusCode()).as(quantity).isEqualTo(HttpStatus.OK);
            assertThat(refused.getBody())
                    .contains("role=\"alert\"", "Please enter a quantity from 1 to 1,000.")
                    .contains("value=\"DN-2041\"");
        }
        assertThat(stockOf(SKU)).isEqualTo(before);
        assertThat(receiptCount()).isZero();
    }

    @Test
    void anUnknownProductIsShownOnTheForm() {
        ResponseEntity<String> refused = receive("NO-SUCH-PRODUCT", "24", "DN-2041");

        assertThat(refused.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(refused.getBody()).contains("role=\"alert\"", "We have no product with the number NO-SUCH-PRODUCT.");
        assertThat(receiptCount()).isZero();
    }

    /** MySQL matches a product number whatever its case. */
    @Test
    void aReceiptIsBookedUnderTheProductsOwnNumber() {
        ResponseEntity<String> received = receive("widget-1", "24", "DN-2041");

        assertThat(received.getStatusCode()).isEqualTo(HttpStatus.FOUND);
        assertThat(orders.sql("SELECT sku FROM goods_receipt")
                        .query(String.class)
                        .single())
                .isEqualTo(SKU);
    }

    @Test
    void thePageListsTheLatestTenReceipts() {
        for (int number = 1; number <= 11; number++) {
            receive(SKU, "1", "DN-" + number + "-END");
        }

        assertThat(api.get("/goods-receipts"))
                .contains(">DN-11-END<", ">DN-2-END<")
                .doesNotContain(">DN-1-END<");
    }

    private ResponseEntity<String> receive(String sku, String quantity, String deliveryNote) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("sku", sku);
        form.add("quantity", quantity);
        form.add("deliveryNote", deliveryNote);
        return api.postForm("/goods-receipts", form);
    }

    private int stockOf(String sku) {
        return inventory
                .sql("SELECT quantity FROM stock WHERE sku = ?")
                .param(sku)
                .query(Integer.class)
                .single();
    }

    private long receiptCount() {
        return orders.sql("SELECT count(*) FROM goods_receipt")
                .query(Long.class)
                .single();
    }
}
