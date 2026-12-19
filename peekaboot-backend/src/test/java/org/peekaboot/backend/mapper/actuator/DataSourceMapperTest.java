package org.peekaboot.backend.mapper.actuator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.peekaboot.backend.datasource.ReportingDataSources.reporting;

import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import net.osslabz.jdbc.DatabaseProduct;
import net.osslabz.jdbc.Host;
import net.osslabz.jdbc.JdbcProperty;
import net.osslabz.jdbc.PropertySource;
import org.junit.jupiter.api.Test;
import org.peekaboot.backend.actuator.parsed.HealthResponse;
import org.peekaboot.backend.config.PeekabootJson;
import org.peekaboot.backend.datasource.DataSourceMetadata;
import org.peekaboot.backend.domain.datasource.DataSourceInfo;
import org.peekaboot.backend.domain.health.HealthStatus;
import org.peekaboot.backend.masking.MaskingEngine;

class DataSourceMapperTest {

    private final DataSourceMapper mapper = new DataSourceMapper(new MaskingEngine());

    @Test
    void masksSensitiveProperties() {
        DataSourceMetadata metadata = metadata(
                "ds",
                DatabaseProduct.H2,
                Map.of(
                        "user", new JdbcProperty(PropertySource.QUERY, "admin"),
                        "password", new JdbcProperty(PropertySource.QUERY, "secret123")));

        List<DataSourceInfo> result = mapper.map(List.of(metadata), null, false);

        assertThat(result.get(0).properties()).containsEntry("user", "admin");
        assertThat(result.get(0).properties()).containsEntry("password", "******");
    }

    @Test
    void aggregatesHealthStatus() {
        DataSourceMetadata metadata = metadata("primaryDS");

        HealthResponse health = new HealthResponse(
                "UP", Map.of("db", new HealthResponse.ComponentDescriptor("UP", null, false, Map.of(), null)));

        List<DataSourceInfo> result = mapper.map(List.of(metadata), health, false);
        assertThat(result.get(0).health()).isEqualTo(HealthStatus.UP);
    }

    /**
     * With two DataSources Spring's {@code db} contributor is a composite: one child per
     * DataSource bean, named after it. Each row must show its own status, not the composite's
     * aggregate - otherwise one DataSource being down marks both rows down.
     */
    @Test
    void readsEachDataSourcesOwnStatusFromInsideACompositeDb() {
        HealthResponse health = new HealthResponse(
                "DOWN",
                Map.of(
                        "db",
                        new HealthResponse.ComponentDescriptor(
                                "DOWN",
                                null,
                                false,
                                null,
                                Map.of(
                                        "primary",
                                                new HealthResponse.ComponentDescriptor(
                                                        "UP", null, false, Map.of(), null),
                                        "reporting",
                                                new HealthResponse.ComponentDescriptor(
                                                        "DOWN", null, false, Map.of(), null)))));

        List<DataSourceInfo> result = mapper.map(List.of(metadata("primary"), metadata("reporting")), health, false);

        assertThat(result)
                .extracting(DataSourceInfo::name, DataSourceInfo::health)
                .containsExactly(tuple("primary", HealthStatus.UP), tuple("reporting", HealthStatus.DOWN));
    }

    /** A DataSource the composite does not know (a bean Spring's indicator skipped) gets the composite's status. */
    @Test
    void fallsBackToTheCompositesStatusForADataSourceWithoutItsOwnChild() {
        HealthResponse health = new HealthResponse(
                "UP",
                Map.of(
                        "db",
                        new HealthResponse.ComponentDescriptor(
                                "UP",
                                null,
                                false,
                                null,
                                Map.of(
                                        "primary",
                                        new HealthResponse.ComponentDescriptor("UP", null, false, Map.of(), null)))));

        List<DataSourceInfo> result = mapper.map(List.of(metadata("other")), health, false);

        assertThat(result.get(0).health()).isEqualTo(HealthStatus.UP);
    }

    /** The health endpoint may be off; the row then says unknown rather than guessing UP. */
    @Test
    void reportsUnknownHealthWithoutAHealthResponse() {
        List<DataSourceInfo> result = mapper.map(List.of(metadata("ds")), null, false);

        assertThat(result).extracting(DataSourceInfo::health).containsExactly(HealthStatus.UNKNOWN);
    }

    @Test
    void mapsAnEmptyListToNoDataSources() {
        List<DataSourceInfo> result = mapper.map(List.of(), null, false);
        assertThat(result).isEmpty();
    }

    /** The product comes from the parsed JDBC URL, which DataSourceMetadata already carries. */
    @Test
    void carriesTheDatabaseProductOfTheJdbcUrl() {
        DataSourceMetadata metadata = metadata("ds", DatabaseProduct.POSTGRESQL, Map.of());

        List<DataSourceInfo> result = mapper.map(List.of(metadata), null, false);

        assertThat(result.get(0).databaseProduct()).isEqualTo("POSTGRESQL");
    }

    /** The dashboard reads the product as its bare name and each host as hostname, port and instance. */
    @Test
    void serialisesTheProductAsItsNameAndEachHostAsItsThreeParts() {
        DataSourceMetadata metadata = new DataSourceMetadata(
                "ds",
                "sa",
                List.of(Host.of("db1", 5432), Host.of("db2", 1433, "SQLEXPRESS")),
                "app",
                DatabaseProduct.POSTGRESQL,
                Map.of(),
                "PostgreSQL",
                "17",
                "driver");

        String json = PeekabootJson.MAPPER.writeValueAsString(mapper.map(List.of(metadata), null, false));

        assertThat(json)
                .contains("\"databaseProduct\":\"POSTGRESQL\"")
                .contains("\"hosts\":[{\"hostname\":\"db1\",\"port\":5432},{\"hostname\":\"db2\",\"port\":1433}]");
    }

    /** The frontend renders a missing database as "-" and no hosts as unknown. */
    @Test
    void aRefusedTargetReachesThePanelWithoutHostDatabaseOrProperties() throws SQLException {
        DataSourceInfo info = mapped("jdbc:sqlserver://db;databaseName={x;password=S3Cy}");

        assertThat(info.hosts()).isEmpty();
        assertThat(info.databaseName()).isNull();
        assertThat(info.properties()).isEmpty();
    }

    @Test
    void aUserAndPasswordBeforeTheHostReachThePanelAsNeitherHostNorProperty() throws SQLException {
        DataSourceInfo info = mapped("jdbc:mysql://ZUSR:S3Cx@db:3306/shop");

        assertThat(info.hosts()).containsExactly(new DataSourceInfo.Host("db", 3306));
        assertThat(info.properties()).doesNotContainKeys("user", "password");
    }

    @Test
    void returnsRealValueWhenUnmaskIsTrue() {
        DataSourceMetadata metadata = metadata(
                "ds", DatabaseProduct.H2, Map.of("password", new JdbcProperty(PropertySource.QUERY, "secret123")));

        List<DataSourceInfo> result = mapper.map(List.of(metadata), null, true);

        assertThat(result.get(0).properties()).containsEntry("password", "secret123");
    }

    private DataSourceInfo mapped(String reportedUrl) throws SQLException {
        return mapper.map(List.of(DataSourceMetadata.read("ds", reporting(reportedUrl))), null, false)
                .getFirst();
    }

    private static DataSourceMetadata metadata(String name) {
        return metadata(name, DatabaseProduct.H2, Map.of());
    }

    private static DataSourceMetadata metadata(
            String name, DatabaseProduct product, Map<String, JdbcProperty> connectionParams) {
        return new DataSourceMetadata(
                name, "sa", List.of(), "app", product, connectionParams, product.name(), "1", "driver");
    }
}
