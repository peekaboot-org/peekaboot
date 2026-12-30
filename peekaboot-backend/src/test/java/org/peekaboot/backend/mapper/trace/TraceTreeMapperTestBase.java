package org.peekaboot.backend.mapper.trace;

import java.util.List;
import org.peekaboot.backend.domain.trace.TraceTree;
import org.peekaboot.backend.masking.MaskingEngine;
import org.peekaboot.backend.stacktrace.StackTraceRules;
import org.peekaboot.backend.systems.SystemCatalogues;
import org.peekaboot.backend.tracing.store.TraceData;

/** The mappers and the calls on them that the {@link TraceTreeMapper} test classes share. */
abstract class TraceTreeMapperTestBase {

    protected static final TraceTreeMapper mapper = mapperWith(SqlFormatter.NONE);

    protected static final WireStackTraces stackTraces =
            new WireStackTraces(new MaskingEngine(), new StackTraceRules(List.of(), List.of()));

    protected static final WireStackTraces foldingStackTraces = new WireStackTraces(
            new MaskingEngine(), new StackTraceRules(List.of("org.springframework"), List.of("org.peekaboot.app")));

    protected static TraceTreeMapper mapperWith(SqlFormatter sqlFormatter) {
        MaskingEngine maskingEngine = new MaskingEngine();
        return new TraceTreeMapper(
                maskingEngine, sqlFormatter, new TraceRequests(maskingEngine), CallTargets.NONE, SystemCatalogues.NONE);
    }

    protected static TraceTree map(TraceTreeMapper treeMapper, TraceData traceData) {
        return treeMapper.map(traceData, treeMapper.served(traceData, stackTraces, SystemCatalogues.NONE.perRequest()));
    }

    protected static TraceTree mapFolding(TraceData traceData) {
        return mapper.map(traceData, mapper.served(traceData, foldingStackTraces, SystemCatalogues.NONE.perRequest()));
    }

    protected static TraceTree mapSubtree(TraceTreeMapper treeMapper, TraceData traceData, String subtreeRootSpanId) {
        return treeMapper.mapSubtree(
                traceData,
                subtreeRootSpanId,
                treeMapper.served(traceData, stackTraces, SystemCatalogues.NONE.perRequest()));
    }
}
