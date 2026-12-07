package org.peekaboot.testingapp.integration;

import static org.awaitility.Awaitility.await;

import reactor.core.scheduler.Schedulers;

/**
 * Boot's reactive Redis health indicator runs on Reactor's shared boundedElastic threads, which
 * outlive the context that started them and make Tomcat report a leak when it stops. A class whose
 * context reads Redis health calls {@link #shutDown} from an {@code @AfterAll}: JUnit runs that
 * before the Spring extension closes the context, and {@link StartsContainers} keeps every other
 * class away.
 */
final class ReactorSchedulers {

    private ReactorSchedulers() {}

    static void shutDown() {
        Schedulers.shutdownNow();
        await().until(() -> Thread.getAllStackTraces().keySet().stream()
                .noneMatch(thread -> thread.getName().startsWith("boundedElastic")));
    }
}
