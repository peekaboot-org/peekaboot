package org.peekaboot.autoconfigure;

import java.lang.reflect.InvocationTargetException;

/** Starts an application on the class path of a loader of its own, which some jars are really missing from. */
final class ReducedLaunch {

    private ReducedLaunch() {}

    /** Calls the public static {@code run()} of that loader's own copy of {@code launch}, a public class. */
    static void run(Class<?> launch, ClassLoader classLoader) throws Throwable {
        Thread thread = Thread.currentThread();
        ClassLoader original = thread.getContextClassLoader();
        thread.setContextClassLoader(classLoader);
        try {
            classLoader.loadClass(launch.getName()).getMethod("run").invoke(null);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        } finally {
            thread.setContextClassLoader(original);
        }
    }
}
