package org.peekaboot.testsupport;

import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.jar.Attributes;
import java.util.jar.JarFile;

/**
 * The test class path with some jars really missing, for an application that does not have them. Spring Boot's
 * {@code FilteredClassLoader} cannot stand in for one, since the classes it hides still link through its parent.
 */
public final class ReducedClassPath {

    private ReducedClassPath() {}

    /** A loader of its own over every class path entry but those whose file name starts with one of the prefixes. */
    public static URLClassLoader without(String... jarPrefixes) throws IOException {
        List<URL> entries = new ArrayList<>();
        for (Path entry : classPath()) {
            String fileName = entry.toFile().getName();
            if (Arrays.stream(jarPrefixes).noneMatch(fileName::startsWith)) {
                entries.add(entry.toUri().toURL());
            }
        }
        return new URLClassLoader(entries.toArray(URL[]::new), ClassLoader.getPlatformClassLoader());
    }

    /** Surefire passes the class path as the {@code Class-Path} attribute of a single jar's manifest. */
    private static List<Path> classPath() throws IOException {
        String[] entries = System.getProperty("java.class.path").split(File.pathSeparator);
        if (entries.length == 1 && entries[0].endsWith(".jar")) {
            Path jar = Path.of(entries[0]).toAbsolutePath();
            try (JarFile jarFile = new JarFile(jar.toFile())) {
                String manifestClassPath =
                        jarFile.getManifest().getMainAttributes().getValue(Attributes.Name.CLASS_PATH);
                if (manifestClassPath != null) {
                    return Arrays.stream(manifestClassPath.trim().split("\\s+"))
                            .map(entry -> Path.of(jar.toUri().resolve(entry)))
                            .toList();
                }
            }
        }
        return Arrays.stream(entries).map(Path::of).toList();
    }
}
