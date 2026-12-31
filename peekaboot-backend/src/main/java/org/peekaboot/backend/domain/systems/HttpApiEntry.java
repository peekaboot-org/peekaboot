package org.peekaboot.backend.domain.systems;

import java.util.List;
import org.peekaboot.backend.systems.callers.Callers;

/**
 * The requests the app's HTTP API answered.
 *
 * @param routeCount how many methods and routes answered them
 * @param topRoutes the five busiest of them, busiest first
 * @param callers who sent the requests in the window, or in the stored traces of an ended run
 */
public record HttpApiEntry(Traffic traffic, int routeCount, List<RouteEntry> topRoutes, Callers callers) {

    public HttpApiEntry {
        topRoutes = List.copyOf(topRoutes);
    }
}
