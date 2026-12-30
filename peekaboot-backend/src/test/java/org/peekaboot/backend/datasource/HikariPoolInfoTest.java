package org.peekaboot.backend.datasource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import ch.qos.logback.classic.Level;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.pool.ProxyConnection;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import javax.sql.DataSource;
import net.ttddyy.dsproxy.support.ProxyDataSourceBuilder;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.peekaboot.testsupport.LogCapture;
import org.peekaboot.testsupport.SettledHikariDataSource;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.jdbc.datasource.LazyConnectionDataSourceProxy;
import org.springframework.jdbc.datasource.lookup.AbstractRoutingDataSource;

class HikariPoolInfoTest {

    private final HikariPoolInfo poolInfo = new HikariPoolInfo();

    @Test
    void settingsOfReadsAHikariPoolsSizingAndTimeout() {
        // an unsealed HikariDataSource answers its config MXBean without ever opening the pool
        try (HikariDataSource hikari = new HikariDataSource()) {
            hikari.setMinimumIdle(3);
            hikari.setMaximumPoolSize(7);
            hikari.setConnectionTimeout(2500);

            assertThat(poolInfo.settingsOf(hikari)).contains(new HikariPoolInfo.PoolSettings(3, 7, 2500));
        }
    }

    @Test
    void settingsOfIsEmptyForAnyOtherDataSource() {
        assertThat(poolInfo.settingsOf(mock(DataSource.class))).isEmpty();
    }

    @Test
    void readsTheConfiguredUrlOfAPoolThatNeverStarted() {
        try (HikariDataSource hikari = new HikariDataSource()) {
            hikari.setJdbcUrl("jdbc:h2:mem:orders");

            assertThat(poolInfo.jdbcUrlOf(hikari)).contains("jdbc:h2:mem:orders");
        }
    }

    @Test
    void aHikariPoolBehindAProxyIsDescribed() {
        try (HikariDataSource hikari = new HikariDataSource()) {
            hikari.setJdbcUrl("jdbc:h2:mem:orders");

            assertThat(poolInfo.jdbcUrlOf(new DelegatingDataSource(hikari))).contains("jdbc:h2:mem:orders");
        }
    }

    @Test
    void aPoolWithoutAConfiguredUrlHasNone() {
        try (HikariDataSource hikari = new HikariDataSource()) {
            assertThat(poolInfo.jdbcUrlOf(hikari)).isEmpty();
        }
    }

    @Test
    void aRoutingDataSourceWithoutADefaultTargetHasNone() {
        assertThat(poolInfo.jdbcUrlOf(new TenantRoutingDataSource())).isEmpty();
    }

    @Test
    void aDataSourceThatIsNoHikariPoolHasNoConnection() {
        assertThat(poolInfo.jdbcUrlOf(new NeverConnectsDataSource())).isEmpty();
    }

    static Stream<Arguments> wrappings() {
        return Stream.of(
                wrapping("plain", pool -> pool),
                wrapping(
                        "datasource-proxy",
                        pool -> ProxyDataSourceBuilder.create(pool).buildProxy()),
                wrapping("lazy", LazyConnectionDataSourceProxy::new));
    }

    private static Arguments wrapping(String name, UnaryOperator<DataSource> wrapping) {
        return Arguments.argumentSet(name, wrapping);
    }

    @ParameterizedTest
    @MethodSource("wrappings")
    void stateOfCountsTheConnectionsOfARunningPool(UnaryOperator<DataSource> wrapping) throws SQLException {
        try (HikariDataSource hikari = pool("counted")) {
            hikari.setMaximumPoolSize(2);
            try (Connection borrowed = hikari.getConnection()) {
                assertThat(borrowed.isValid(1)).isTrue();

                assertThat(poolInfo.stateOf(wrapping.apply(hikari)))
                        .contains(new PoolState(0, 1, 0, 1, 2, true, IdleLevel.LOW));
            }
            assertThat(poolInfo.stateOf(wrapping.apply(hikari)))
                    .contains(new PoolState(1, 0, 0, 1, 2, true, IdleLevel.OK));
        }
    }

    @Test
    void stateOfReportsThePoolsAutoCommitSetting() throws SQLException {
        try (HikariDataSource hikari = pool("manual")) {
            hikari.setAutoCommit(false);
            hikari.getConnection().close();

            assertThat(poolInfo.stateOf(hikari)).map(PoolState::autoCommit).contains(false);
        }
    }

    @Test
    void stateOfReportsAPoolThatNeverStartedAsEmptyAndLeavesItUnstarted() {
        try (HikariDataSource hikari = pool("unstarted")) {
            assertThat(poolInfo.stateOf(hikari)).contains(new PoolState(0, 0, 0, 0, 1, true, IdleLevel.OK));
            assertThat(hikari.isRunning()).isFalse();
        }
    }

    @Test
    void theLevelFollowsAMinimumIdleChangedWhileThePoolRuns() throws SQLException {
        try (HikariDataSource hikari = pool("changed")) {
            hikari.setMaximumPoolSize(2);
            hikari.getConnection().close();
            assertThat(poolInfo.stateOf(hikari)).map(PoolState::level).contains(IdleLevel.OK);

            hikari.getHikariConfigMXBean().setMinimumIdle(2);

            assertThat(poolInfo.stateOf(hikari)).map(PoolState::level).contains(IdleLevel.LOW);
        }
    }

    @Test
    void aDataSourceThatIsNoHikariPoolHasNoStateAndNoPoolName() {
        assertThat(poolInfo.stateOf(new NeverConnectsDataSource())).isEmpty();
        assertThat(poolInfo.poolNameOf(new NeverConnectsDataSource())).isEmpty();
    }

    @Test
    void aDataSourceThatThrowsOnUnwrapHasNoStateAndNoPoolName() {
        assertThat(poolInfo.stateOf(new TenantRoutingDataSource())).isEmpty();
        assertThat(poolInfo.poolNameOf(new TenantRoutingDataSource())).isEmpty();
    }

    /** jTDS has neither of the Wrapper methods, and calling one throws an Error. */
    @Test
    void aDataSourceOlderThanWrapperHasNoStateAndNoPoolName() {
        DataSource old = new DelegatingDataSource() {
            @Override
            public boolean isWrapperFor(Class<?> type) {
                throw new AbstractMethodError("isWrapperFor");
            }
        };

        assertThat(poolInfo.stateOf(old)).isEmpty();
        assertThat(poolInfo.poolNameOf(old)).isEmpty();
    }

    @ParameterizedTest
    @MethodSource("wrappings")
    void poolNameOfReadsTheNameThroughAWrapper(UnaryOperator<DataSource> wrapping) {
        try (HikariDataSource hikari = pool("orders")) {
            assertThat(poolInfo.poolNameOf(wrapping.apply(hikari))).contains("orders");
        }
    }

    @Test
    void aPoolWithoutANameHasNone() {
        try (HikariDataSource hikari = new HikariDataSource()) {
            assertThat(poolInfo.poolNameOf(hikari)).isEmpty();
        }
    }

    @Test
    void schemaOfReadsTheSchemaAPoolIsConfiguredWith() {
        try (HikariDataSource hikari = new HikariDataSource()) {
            hikari.setSchema("sales");

            assertThat(poolInfo.schemaOf(hikari)).contains("sales");
        }
    }

    @Test
    void aPoolWithoutASchemaAndADataSourceThatIsNoPoolHaveNone() {
        try (HikariDataSource hikari = new HikariDataSource()) {
            assertThat(poolInfo.schemaOf(hikari)).isEmpty();
        }
        assertThat(poolInfo.schemaOf(new NeverConnectsDataSource())).isEmpty();
    }

    @Test
    void evictTakesAPoolsOwnConnectionOutOfIt() throws SQLException {
        try (HikariDataSource hikari = pool("evicting");
                Connection connection = hikari.getConnection()) {
            assertThat(poolInfo.evict(hikari, connection)).isTrue();

            assertThat(hikari.getHikariPoolMXBean().getActiveConnections()).isZero();
        }
    }

    @Test
    void evictLeavesAConnectionOfAnotherPoolAlone() throws SQLException {
        try (LogCapture log = LogCapture.attach(HikariPoolInfo.class);
                HikariDataSource owner = pool("owner");
                HikariDataSource other = pool("other");
                Connection connection = owner.getConnection()) {
            other.getConnection().close();

            assertThat(poolInfo.evict(other, connection)).isFalse();

            connection.close();
            assertThat(owner.getHikariPoolMXBean().getIdleConnections()).isEqualTo(1);
            assertThat(log.events()).isEmpty();
        }
    }

    @Test
    void aHikariThatDoesNotShowAConnectionsPoolIsReportedOnce() {
        // its internals answer null, as they do for a Hikari that renamed or closed them
        Connection unreadable = mock(ProxyConnection.class);

        try (LogCapture log = LogCapture.attach(HikariPoolInfo.class);
                HikariDataSource hikari = pool("unreadable")) {
            assertThat(poolInfo.evict(hikari, unreadable)).isFalse();
            assertThat(poolInfo.evict(hikari, unreadable)).isFalse();

            assertThat(log.events()).singleElement().satisfies(event -> {
                assertThat(event.getLevel()).isEqualTo(Level.WARN);
                assertThat(event.getFormattedMessage())
                        .isEqualTo("Cannot tell which pool a Hikari connection belongs to. SQL Studio returns its"
                                + " connections to the pool instead of closing them, so session settings a statement"
                                + " changed can reach the application.");
            });
        }
    }

    @Test
    void evictLeavesAWrappedConnectionAndANonHikariPoolAlone() throws SQLException {
        try (HikariDataSource hikari = pool("wrapped");
                Connection wrapped = new LazyConnectionDataSourceProxy(hikari).getConnection();
                Connection own = hikari.getConnection()) {
            assertThat(poolInfo.evict(hikari, wrapped)).isFalse();
            assertThat(poolInfo.evict(new NeverConnectsDataSource(), own)).isFalse();

            assertThat(hikari.getHikariPoolMXBean().getActiveConnections()).isEqualTo(1);
        }
    }

    private static HikariDataSource pool(String name) {
        HikariDataSource hikari = new SettledHikariDataSource();
        hikari.setPoolName(name);
        hikari.setJdbcUrl("jdbc:h2:mem:" + name);
        hikari.setMaximumPoolSize(1);
        hikari.setMinimumIdle(0);
        return hikari;
    }

    /** Routes by a tenant key that is unset outside a request, and has no default target. */
    static final class TenantRoutingDataSource extends AbstractRoutingDataSource {

        TenantRoutingDataSource() {
            setTargetDataSources(Map.of("tenant-a", new NeverConnectsDataSource()));
            afterPropertiesSet();
        }

        @Override
        protected @Nullable Object determineCurrentLookupKey() {
            return null;
        }
    }
}
