package org.peekaboot.backend.datasource;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;

class DataSourceMatcherTest {

    private final Map<DataSource, String> poolNames = new HashMap<>();
    private final Map<String, DataSource> beans = new LinkedHashMap<>();

    private void bean(String name, String poolName) {
        DataSource dataSource = new NeverConnectsDataSource();
        beans.put(name, dataSource);
        if (poolName != null) {
            poolNames.put(dataSource, poolName);
        }
    }

    private Optional<String> beanFor(String spanDataSourceName) {
        return new DataSourceMatcher(beans, dataSource -> Optional.ofNullable(poolNames.get(dataSource)))
                .resolve()
                .beanFor(spanDataSourceName);
    }

    @Test
    void theDataSourceIsTheOneWhosePoolTheTraceNames() {
        bean("dataSource", "orders-db");
        bean("inventory", "inventory-db");

        assertThat(beanFor("orders-db")).contains("dataSource");
        assertThat(beanFor("gone")).isEmpty();
        assertThat(beanFor(null)).isEmpty();
    }

    @Test
    void twoUnnamedSourcesMatchNothingWithoutAName() {
        bean("a", null);
        bean("b", null);

        assertThat(beanFor(null)).isEmpty();
    }

    @Test
    void aNameThatFitsTwoDataSourcesFitsNone() {
        bean("a", "shared");
        bean("b", "shared");
        assertThat(beanFor("shared")).isEmpty();

        beans.clear();
        poolNames.clear();
        bean("orders", null);
        bean("b", "orders");
        assertThat(beanFor("orders")).isEmpty();
    }

    @Test
    void onlyAGeneratedPoolNameCountsAsNone() {
        bean("orders", "HikariPool-orders");
        bean("inventory", "HikariPool-12");

        assertThat(beanFor("HikariPool-orders")).contains("orders");
        assertThat(beanFor("orders")).isEmpty();
        assertThat(beanFor("inventory")).contains("inventory");
    }

    @Test
    void aGeneratedNameBesideNoOtherSourceStillNeedsItsName() {
        bean("orders", "HikariPool-orders");

        assertThat(beanFor("petclinic")).isEmpty();
    }

    @Test
    void aBeanNameFitsOnlyASourceWhosePoolHasNoNameOfItsOwn() {
        bean("inventory", "inventory-db");
        bean("orders", "HikariPool-1");

        assertThat(beanFor("inventory")).isEmpty();
        assertThat(beanFor("orders")).contains("orders");

        poolNames.clear();
        bean("orders", null);
        assertThat(beanFor("orders")).contains("orders");
    }

    @Test
    void anOnlyUnnamedSourceIsTheOneWhateverTheTraceCalledIt() {
        bean("dataSource", "HikariPool-1");
        assertThat(beanFor("petclinic")).contains("dataSource");

        beans.clear();
        poolNames.clear();
        bean("dataSource", null);
        assertThat(beanFor("petclinic")).contains("dataSource");
    }

    @Test
    void anOnlyNamedSourceNeedsItsName() {
        bean("dataSource", "orders-db");

        assertThat(beanFor("reporting-db")).isEmpty();
        assertThat(beanFor("orders-db")).contains("dataSource");
    }

    @Test
    void noSourcesNoMatch() {
        assertThat(beanFor("petclinic")).isEmpty();
    }

    @Test
    void aNullNameMatchesOnlyAnOnlyUnnamedSource() {
        bean("dataSource", null);
        assertThat(beanFor(null)).contains("dataSource");

        beans.clear();
        poolNames.clear();
        bean("dataSource", "orders-db");
        assertThat(beanFor(null)).isEmpty();
    }

    @Test
    void aNonHikariOnlySourceMatches() {
        bean("dataSource", null);

        assertThat(beanFor("whatever")).contains("dataSource");
    }

    @Test
    void twoNonHikariSourcesMatchNothing() {
        bean("a", null);
        bean("b", null);

        assertThat(beanFor("whatever")).isEmpty();
    }
}
