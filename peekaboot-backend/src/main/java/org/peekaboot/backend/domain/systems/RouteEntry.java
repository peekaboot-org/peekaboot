package org.peekaboot.backend.domain.systems;

/**
 * The requests answered on one method and route. The stored traces count every method, as the route filter
 * lists them.
 *
 * @param route the matched pattern, such as {@code /persons/{id}}
 */
public record RouteEntry(String method, String route, Traffic traffic) {}
