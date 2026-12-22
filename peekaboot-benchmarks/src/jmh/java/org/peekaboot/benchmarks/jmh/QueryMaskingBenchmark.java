package org.peekaboot.benchmarks.jmh;

import io.micrometer.common.KeyValue;
import io.micrometer.observation.Observation;
import java.util.List;
import java.util.concurrent.TimeUnit;
import net.ttddyy.dsproxy.QueryInfo;
import net.ttddyy.observation.tracing.QueryContext;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;
import org.peekaboot.backend.tracing.query.QueryTextMaskingObservationFilter;

/**
 * {@link QueryTextMaskingObservationFilter} per statement, on a query context as datasource-micrometer's default plain
 * convention leaves it when the observation filters run, with the statement as written under {@code jdbc.query[0]}.
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Fork(2)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@State(Scope.Thread)
public class QueryMaskingBenchmark {

    private static final String SELECT =
            "select o.id, o.first_name, o.last_name from owners o where o.last_name = 'Davis' and o.id in (6, 7)";

    /** The convention's tag, which the filter replaces with the masked text. */
    private static final KeyValue STATEMENT = KeyValue.of("jdbc.query[0]", SELECT);

    private QueryTextMaskingObservationFilter filter;
    private QueryContext query;

    @Setup
    public void setUp() {
        // QueryParameterAutoConfiguration builds it without arguments
        filter = new QueryTextMaskingObservationFilter();
        query = new QueryContext();
        query.setUrl("jdbc:postgresql://postgres:5432/petclinic");
        query.setDataSourceName("dataSource");
        query.setQueryInfoList(List.of(new QueryInfo(SELECT)));
        query.setQueries(List.of(SELECT));
        query.setContextualName("query");
        query.addLowCardinalityKeyValue(KeyValue.of("jdbc.datasource.name", "dataSource"));
    }

    @Benchmark
    public Observation.Context maskSelect() {
        query.addHighCardinalityKeyValue(STATEMENT);
        return filter.map(query);
    }
}
