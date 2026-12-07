package org.peekaboot.testingapp.integration;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.peekaboot.testingapp.demo.DemoDataReset;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;

class DemoDataResetProfileIT extends TestingAppITBase {

    @Autowired
    private ApplicationContext applicationContext;

    @Test
    void theResetExistsOnlyInTheDemoProfile() {
        assertThat(applicationContext.getBeansOfType(DemoDataReset.class)).isEmpty();
    }
}
