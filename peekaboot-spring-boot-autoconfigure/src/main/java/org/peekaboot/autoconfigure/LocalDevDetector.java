package org.peekaboot.autoconfigure;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.regex.Pattern;
import org.peekaboot.backend.domain.runtime.ContainerRuntime;
import org.springframework.core.NativeDetector;

/**
 * Detects whether the application is running in a local development environment
 * (IDE launch, {@code spring-boot:run}/{@code bootRun}) as opposed to a packaged
 * archive, a servlet container, a container image, a test, an AOT build, or a native
 * image.
 *
 * <p>Starts from the heuristics Spring Boot DevTools uses ({@code DevToolsEnablementDeducer}
 * and {@code DefaultRestartInitializer}): the {@code main} thread runs on the JVM's system
 * class loader (packaged jars use Boot's {@code LaunchedClassLoader}, wars the container's
 * webapp loader) and no test-framework or AOT frames are on the stack. That
 * alone also matches every exploded-classpath launch - a Jib image, Spring Boot's
 * {@code extract} layout, a hand-written {@code java -cp} - so two further signals decide:
 * the class path must contain a build tool's output directory (the positive proof of an
 * IDE, {@code spring-boot:run} or {@code bootRun} launch), and the process must not show
 * a container marker, unless it shows a devcontainer marker as well. The output directory
 * may sit behind a jar's {@code Class-Path} manifest attribute: IntelliJ's "JAR manifest"
 * command-line shortening leaves one temp jar on {@code java.class.path} and moves every
 * real entry into that jar's manifest.
 *
 * <p>With DevTools on the classpath the application is relaunched on the
 * {@code restartedMain} thread under DevTools' {@code RestartClassLoader}
 * before the environment is built. DevTools only reaches that relaunch after
 * its own gate ({@code RestartApplicationListener}, {@code DefaultRestartInitializer})
 * has required a thread named {@code main}, a loader whose class name contains
 * {@code AppClassLoader} and a stack free of the same frames this class skips -
 * so the restart branch does not repeat those three. Its class-path signal is
 * not equivalent, though:
 * DevTools' {@code ChangeableUrls} treats every directory URL on the class
 * path as reloadable, not just a build tool's output directory, so it says yes
 * for a Jib image or an extracted layout too - the exact shapes the build-output
 * check exists to reject. The class-path and container checks below both still
 * apply to this branch.
 *
 * <p>A container marker rejects the launch, unless VS Code Dev Containers or GitHub Codespaces
 * set their marker ({@code REMOTE_CONTAINERS=true} or {@code CODESPACES=true}). Build output
 * on the class path is still required, so a packaged jar in a devcontainer stays a deployment.
 * {@code REMOTE_CONTAINERS} reaches only processes VS Code starts, so an application started
 * by the container's entrypoint or from a {@code docker exec} shell is a deployment. Besides
 * {@code peekaboot.enabled} and the other switches, it needs {@code peekaboot.security.password}
 * or {@code peekaboot.security.enabled=false}.
 */
final class LocalDevDetector {

    private static final Set<String> SKIPPED_STACK_ELEMENTS = Set.of(
            "org.junit.runners.",
            "org.junit.platform.",
            "org.springframework.boot.test.",
            "org.springframework.boot.SpringApplicationAotProcessor",
            "cucumber.runtime.");

    /** Build output directories as IDEs, spring-boot:run and bootRun put them on the class path. */
    private static final Set<String> BUILD_OUTPUT_SUFFIXES = Set.of(
            "/target/classes",
            "/build/classes/java/main",
            "/build/classes/kotlin/main",
            "/build/classes/groovy/main",
            "/build/classes/scala/main",
            "/bin/main");

    /** IntelliJ's own builder: {@code out/production/<module>}. */
    private static final String INTELLIJ_OUTPUT_SEGMENT = "/out/production/";

    private static final Pattern MANIFEST_ENTRY_SEPARATOR = Pattern.compile("\\s+");

    private LocalDevDetector() {}

    /**
     * The launch facts the thread and its stack do not carry: the class path, whether the
     * process runs in a container, whether VS Code Dev Containers or Codespaces started it,
     * and the class loader the JVM starts an application on.
     * A record so tests can state a launch shape outright instead of faking a JVM.
     */
    record LaunchSignals(
            String classPath,
            boolean containerMarkers,
            boolean devcontainerMarkers,
            ClassLoader applicationClassLoader) {

        static LaunchSignals fromRuntime() {
            // a detected runtime means the exploded class path is an image layout, unless a devcontainer marks it
            return new LaunchSignals(
                    System.getProperty("java.class.path", ""),
                    ContainerRuntime.current() != ContainerRuntime.NONE,
                    devcontainerMarkers(System.getenv()),
                    ClassLoader.getSystemClassLoader());
        }

        static boolean devcontainerMarkers(Map<String, String> env) {
            return "true".equals(env.get("REMOTE_CONTAINERS")) || "true".equals(env.get("CODESPACES"));
        }

        boolean buildOutputOnClassPath() {
            for (String entry : classPath.split(Pattern.quote(File.pathSeparator), -1)) {
                if (isBuildOutput(entry)) {
                    return true;
                }
                if (entry.endsWith(".jar")
                        && manifestClassPath(new File(entry)).stream().anyMatch(LaunchSignals::isBuildOutput)) {
                    return true;
                }
            }
            return false;
        }

        private static boolean isBuildOutput(String entry) {
            String normalized = "/" + entry.replace('\\', '/');
            if (normalized.endsWith("/")) {
                normalized = normalized.substring(0, normalized.length() - 1);
            }
            if (normalized.contains(INTELLIJ_OUTPUT_SEGMENT)) {
                return true;
            }
            for (String suffix : BUILD_OUTPUT_SUFFIXES) {
                if (normalized.endsWith(suffix)) {
                    return true;
                }
            }
            return false;
        }

        /**
         * The jar's {@code Class-Path} manifest entries as file paths. The JAR spec makes them
         * URLs relative to the jar's own location; IntelliJ writes absolute {@code file:} URLs.
         * A jar without a manifest, or one that cannot be opened, contributes nothing.
         */
        private static List<String> manifestClassPath(File jar) {
            // no verification: signature checks would read every entry of every jar on the class path
            try (JarFile jarFile = new JarFile(jar, false)) {
                Manifest manifest = jarFile.getManifest();
                String classPath =
                        manifest == null ? null : manifest.getMainAttributes().getValue(Attributes.Name.CLASS_PATH);
                // resolving an empty entry would yield the jar's own directory
                if (classPath == null || classPath.isBlank()) {
                    return List.of();
                }
                URI jarUri = jar.toURI();
                List<String> paths = new ArrayList<>();
                for (String entry : MANIFEST_ENTRY_SEPARATOR.split(classPath.trim(), -1)) {
                    resolvedFilePath(jarUri, entry).ifPresent(paths::add);
                }
                return List.copyOf(paths);
            } catch (IOException e) {
                return List.of();
            }
        }

        /** Empty for a non-file URL, and for an entry that is no URI at all: one bad entry must not hide the rest. */
        private static Optional<String> resolvedFilePath(URI jarUri, String entry) {
            try {
                URI resolved = jarUri.resolve(entry);
                return "file".equals(resolved.getScheme()) ? Optional.of(resolved.getPath()) : Optional.empty();
            } catch (IllegalArgumentException e) {
                return Optional.empty();
            }
        }
    }

    /**
     * What kind of launch this is. {@code TEST} covers an AOT processing run as well as a
     * test: neither serves traffic, and both are recognised by the same stack frames.
     */
    enum LaunchKind {
        LOCAL_DEV,
        TEST,
        DEPLOYMENT
    }

    static LaunchKind launchKind(Thread thread) {
        return launchKind(thread, thread.getStackTrace(), LaunchSignals.fromRuntime());
    }

    static LaunchKind launchKind(Thread thread, StackTraceElement[] stackTrace, LaunchSignals signals) {
        if (isTestLaunch(stackTrace)) {
            return LaunchKind.TEST;
        }
        return isLocalLaunch(thread, signals) ? LaunchKind.LOCAL_DEV : LaunchKind.DEPLOYMENT;
    }

    /** The local-development checks past the stack scan, which {@link #launchKind} has already run. */
    private static boolean isLocalLaunch(Thread thread, LaunchSignals signals) {
        if (NativeDetector.inNativeImage()) {
            return false;
        }
        ClassLoader classLoader = thread.getContextClassLoader();
        if (classLoader == null) {
            return false;
        }
        if (classLoader.getClass().getName().contains("RestartClassLoader")) {
            return isDeveloperLaunch(signals);
        }
        if (!"main".equals(thread.getName())) {
            return false;
        }
        // Object's equals, so identity: a match on the name would also take Jetty's WebAppClassLoader
        return signals.applicationClassLoader().equals(classLoader) && isDeveloperLaunch(signals);
    }

    private static boolean isTestLaunch(StackTraceElement[] stackTrace) {
        for (StackTraceElement element : stackTrace) {
            for (String skipped : SKIPPED_STACK_ELEMENTS) {
                if (element.getClassName().startsWith(skipped)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** The three signals a class loader and a clean stack cannot see, shared by every branch that gets this far. */
    private static boolean isDeveloperLaunch(LaunchSignals signals) {
        // container check first: two file probes, against a scan of every jar manifest on the class path
        return (!signals.containerMarkers() || signals.devcontainerMarkers()) && signals.buildOutputOnClassPath();
    }
}
