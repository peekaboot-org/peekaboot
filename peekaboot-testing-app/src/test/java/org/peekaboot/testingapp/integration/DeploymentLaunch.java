package org.peekaboot.testingapp.integration;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/** Starts the testing app the way a container does, so Peekaboot's launch detection reads a deployment. */
final class DeploymentLaunch {

    private DeploymentLaunch() {}

    /**
     * Runs the application on a fresh thread named {@code deployment-launch}. Its stack holds no test
     * framework and the thread is not {@code main}, so the detection finds neither a test nor a
     * local developer launch and reads a deployment.
     */
    @SuppressWarnings("PMD.PreserveStackTrace") // the ExecutionException only wraps the launch failure
    static ConfigurableApplicationContext start(SpringApplicationBuilder application, String... args) {
        FutureTask<ConfigurableApplicationContext> launch = new FutureTask<>(() -> application.run(args));
        new Thread(launch, "deployment-launch").start();
        try {
            return launch.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while the deployment launch started", e);
        } catch (ExecutionException e) {
            throw new IllegalStateException("the deployment launch failed", e.getCause());
        }
    }
}
