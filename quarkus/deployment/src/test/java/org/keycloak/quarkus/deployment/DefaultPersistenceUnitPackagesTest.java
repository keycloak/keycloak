package org.keycloak.quarkus.deployment;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Enumeration;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Stream;

import org.keycloak.quarkus.runtime.configuration.mappers.DatabasePropertyMappers;

import org.jboss.jandex.AnnotationInstance;
import org.jboss.jandex.AnnotationTarget;
import org.jboss.jandex.DotName;
import org.jboss.jandex.Index;
import org.jboss.jandex.Indexer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/**
 * The default persistence unit declares its packages ({@link DatabasePropertyMappers#DEFAULT_PERSISTENCE_UNIT_PACKAGES}) once
 * a datasource defines a persistence unit through configuration. A model class of Keycloak outside of these packages
 * would only reach the default persistence unit through {@link KeycloakProcessor#assignUnclaimedModelClasses}. This test
 * keeps the list in sync with the model classes.
 */
public class DefaultPersistenceUnitPackagesTest {

    private static final List<DotName> MODEL_CLASS_ANNOTATIONS = Stream.of("Entity", "MappedSuperclass", "Embeddable", "Converter")
            .map(name -> DotName.createSimple("jakarta.persistence." + name)).toList();

    @Test
    public void defaultPersistenceUnitPackagesAreThePackagesOfTheModelClasses() throws IOException {
        Set<String> configured = new TreeSet<>(DatabasePropertyMappers.DEFAULT_PERSISTENCE_UNIT_PACKAGES);
        Set<String> modelPackages = getModelPackagesOfKeycloak();

        assertEquals(modelPackages, configured, "Set DatabasePropertyMappers.DEFAULT_PERSISTENCE_UNIT_PACKAGES to the packages of the model classes");
    }

    /**
     * The packages of the JPA model classes in the Keycloak code of the test class path. This code is in the jars of the
     * Keycloak modules, or in their class directories when the modules are built in the same Maven run or in an IDE.
     */
    private static Set<String> getModelPackagesOfKeycloak() throws IOException {
        Indexer indexer = new Indexer();
        int sources = 0;
        // surefire runs the tests with a manifest-only jar, and lists the real class path in a property of its own
        String classPath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        for (String entry : classPath.split(File.pathSeparator)) {
            Path path = Paths.get(entry);
            if (Files.isDirectory(path)) {
                if (isKeycloakClassDirectory(path)) {
                    indexDirectory(indexer, path);
                    sources++;
                }
            } else if (isKeycloakJar(path)) {
                indexJar(indexer, path);
                sources++;
            }
        }
        assertNotEquals(0, sources, "No Keycloak classes found in the class path " + classPath);

        Index index = indexer.complete();
        Set<String> packages = new TreeSet<>();
        for (DotName modelClassAnnotation : MODEL_CLASS_ANNOTATIONS) {
            for (AnnotationInstance annotation : index.getAnnotations(modelClassAnnotation)) {
                if (annotation.target().kind() == AnnotationTarget.Kind.CLASS) {
                    packages.add(annotation.target().asClass().name().packagePrefix());
                }
            }
        }
        assertFalse(packages.isEmpty(), "No model class found in the Keycloak code of the class path");
        return packages;
    }

    private static boolean isKeycloakJar(Path path) {
        String fileName = path.getFileName() == null ? "" : path.getFileName().toString();
        return fileName.startsWith("keycloak-") && fileName.endsWith(".jar") && !fileName.endsWith("-tests.jar");
    }

    /**
     * The class directory of a Keycloak module, such as {@code target/classes} of a module built in the same Maven run.
     * Test class directories are excluded. Tests define entities of their own.
     */
    private static boolean isKeycloakClassDirectory(Path path) {
        if (!Files.isDirectory(path.resolve("org").resolve("keycloak"))) {
            return false;
        }
        for (Path segment : path.toAbsolutePath()) {
            String name = segment.toString();
            if (name.equals("test-classes") || name.equals("test")) {
                return false;
            }
        }
        return true;
    }

    private static void indexJar(Indexer indexer, Path jarPath) throws IOException {
        try (JarFile jar = new JarFile(jarPath.toFile())) {
            Enumeration<JarEntry> entries = jar.entries();
            while (entries.hasMoreElements()) {
                JarEntry jarEntry = entries.nextElement();
                if (isClassFile(jarEntry.getName())) {
                    try (InputStream in = jar.getInputStream(jarEntry)) {
                        indexer.index(in);
                    }
                }
            }
        }
    }

    private static void indexDirectory(Indexer indexer, Path directory) throws IOException {
        try (Stream<Path> files = Files.walk(directory)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                if (isClassFile(directory.relativize(file).toString().replace(File.separatorChar, '/'))) {
                    try (InputStream in = Files.newInputStream(file)) {
                        indexer.index(in);
                    }
                }
            }
        }
    }

    private static boolean isClassFile(String relativeName) {
        return relativeName.endsWith(".class") && !relativeName.startsWith("META-INF/") && !relativeName.endsWith("module-info.class");
    }
}
