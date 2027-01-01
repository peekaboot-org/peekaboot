package org.peekaboot.testingapp;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;

@EnableCaching
@EnableAsync
@EnableScheduling
@SpringBootApplication
public class TestingApp {

    static {
        // Starts the JDK's delay thread before spring-web's read timeout does on a request thread, which would pin
        // the webapp class loader to it: https://github.com/rvullriede/spring-framework/pull/3
        new CompletableFuture<Void>().completeOnTimeout(null, 1, TimeUnit.MILLISECONDS);
    }

    public static void main(String[] args) {

        SpringApplication.run(TestingApp.class, args);
    }
}
