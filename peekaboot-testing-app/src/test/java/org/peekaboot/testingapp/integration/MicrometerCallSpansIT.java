package org.peekaboot.testingapp.integration;

import org.peekaboot.testingapp.TestingApp;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

@StartsContainers
@SpringBootTest(
        classes = TestingApp.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {CallSpansContract.MESSAGING_ON, CallSpansContract.CACHE_ON})
@ActiveProfiles("test")
class MicrometerCallSpansIT extends CallSpansContract {

    @Override
    protected void assertConventionIsActive() {}

    @Override
    protected boolean serverSpanHasOpenTelemetryNames() {
        return false;
    }
}
