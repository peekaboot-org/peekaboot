package org.peekaboot.testsupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.URLClassLoader;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;

class ReducedClassPathTest {

    @Test
    void aNamedJarIsMissingAndTheRestIsLoadedAnew() throws IOException, ClassNotFoundException {
        try (URLClassLoader reduced = ReducedClassPath.without("slf4j-api-")) {
            assertThatThrownBy(() -> reduced.loadClass(Logger.class.getName()))
                    .isInstanceOf(ClassNotFoundException.class);
            assertThat(reduced.loadClass(Checkout.class.getName()).getClassLoader())
                    .isSameAs(reduced);
        }
    }
}
