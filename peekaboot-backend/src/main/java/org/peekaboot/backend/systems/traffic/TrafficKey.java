package org.peekaboot.backend.systems.traffic;

import org.peekaboot.backend.systems.SystemKey;

/** What a call is counted toward: a system the app called, or a way traffic came in. */
public sealed interface TrafficKey {

    /** A call the app made to {@code system}, a sent message included. */
    record Outgoing(SystemKey system) implements TrafficKey {}

    /** A message the app received from {@code broker}. */
    record Consumed(SystemKey broker) implements TrafficKey {}

    /** A request the app's HTTP API answered. */
    record HttpApi() implements TrafficKey {}

    /** A request answered on {@code route}, the matched pattern such as {@code /persons/{id}}. */
    record Route(String method, String route) implements TrafficKey {}

    /** A run of a scheduled task. */
    record Scheduled() implements TrafficKey {}
}
