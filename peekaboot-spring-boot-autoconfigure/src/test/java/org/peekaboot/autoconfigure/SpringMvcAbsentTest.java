package org.peekaboot.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.net.URLClassLoader;
import org.junit.jupiter.api.Test;
import org.peekaboot.testsupport.ReducedClassPath;
import org.springframework.util.ClassUtils;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * The starter does not bring Spring MVC, and a servlet application can serve its requests with
 * something else. A {@code FilteredClassLoader} cannot stand in for that application, since the
 * classes it hides still link through its parent, so the launch here runs on a class path the
 * Spring MVC jars are really missing from.
 */
class SpringMvcAbsentTest {

    @Test
    void aServletApplicationWithoutSpringMvcStartsWithPeekabootOn() throws IOException {
        try (URLClassLoader withoutSpringMvc = ReducedClassPath.without("spring-webmvc-", "spring-boot-webmvc-")) {
            assertThat(ClassUtils.isPresent(WebMvcConfigurer.class.getName(), withoutSpringMvc))
                    .as("the launch must run without Spring MVC, or it shows nothing")
                    .isFalse();

            assertThatCode(() -> launchOn(withoutSpringMvc)).doesNotThrowAnyException();
        }
    }

    private static void launchOn(ClassLoader classLoader) throws Throwable {
        Thread thread = Thread.currentThread();
        ClassLoader original = thread.getContextClassLoader();
        thread.setContextClassLoader(classLoader);
        try {
            classLoader
                    .loadClass(SpringMvcAbsentLaunch.class.getName())
                    .getMethod("run")
                    .invoke(null);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        } finally {
            thread.setContextClassLoader(original);
        }
    }
}
