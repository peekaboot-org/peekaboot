package org.peekaboot.backend.testsupport;

import java.util.List;
import java.util.Map;
import org.peekaboot.backend.masking.MaskingEngine;
import org.peekaboot.backend.systems.DeclaredSystem;
import org.peekaboot.backend.systems.DeclaredSystems;
import org.peekaboot.backend.systems.SpanSystems;
import org.peekaboot.backend.systems.SystemCatalogues;
import org.peekaboot.backend.systems.SystemDetails;
import org.peekaboot.backend.systems.SystemKey;
import org.peekaboot.backend.systems.config.HttpService;
import org.peekaboot.backend.tracing.store.TraceStore;

/** A running app that declares an SQL pool {@code orders-db} and an HTTP service {@code profile-service}. */
public final class ConnectedSystems {

    public static final SystemKey ORDERS = SystemKey.sqlPool("orders-db");

    private ConnectedSystems() {}

    public static SystemCatalogues declaring(TraceStore store) {
        return declaring(store, Map.of());
    }

    /** As {@link #declaring(TraceStore)}, with {@code seenThisRun} for the systems the run's spans have named. */
    public static SystemCatalogues declaring(TraceStore store, Map<SystemKey, SystemDetails> seenThisRun) {
        DeclaredSystems declared = new DeclaredSystems(
                () -> List.of(() ->
                        List.of(new DeclaredSystem(ORDERS, SystemDetails.empty().withPool("orders-db")))),
                () -> null,
                () -> List.of(new HttpService(
                        "app.profile-service.url", "http", "127.0.0.1", 18093, List.of(), "http://127.0.0.1:18093")),
                List::of,
                () -> 0);
        declared.markReady();
        return new SystemCatalogues(declared, new SpanSystems(new MaskingEngine()), () -> seenThisRun, () -> store);
    }
}
