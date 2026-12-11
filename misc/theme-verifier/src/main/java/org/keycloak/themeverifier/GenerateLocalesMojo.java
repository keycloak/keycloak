/*
 * Copyright 2025 Red Hat, Inc. and/or its affiliates
 * and other contributors as indicated by the @author tags.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.keycloak.themeverifier;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.apache.maven.model.Resource;
import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.project.MavenProject;

/**
 * Derives the <code>locales</code> property of the <code>base</code> themes from the available
 * <code>messages_&lt;locale&gt;.properties</code> files, so it doesn't need to be maintained by hand.
 * <p>
 * For each theme type (for example <code>login</code> or <code>admin</code>), the locales of all themes in the
 * project's resource directories and in the additional resource directories are combined.
 * The result is appended to the <code>theme.properties</code> of the <code>base</code> theme of that type
 * in the build output directory, so the source files stay untouched.
 */
@Mojo(name = "generate-locales", defaultPhase = LifecyclePhase.PROCESS_RESOURCES, threadSafe = true)
public class GenerateLocalesMojo extends AbstractMojo {

    private static final String LOCALES = "locales";

    private static final Pattern MESSAGES_FILE = Pattern.compile("messages_(.+)\\.properties");

    @Parameter(defaultValue = "${project}", readonly = true)
    private MavenProject mavenProject;

    @Parameter(defaultValue = "${project.build.outputDirectory}", readonly = true)
    private File outputDirectory;

    /**
     * Resource directories of other modules that contribute messages to themes of this module, for example the
     * admin UI. Each directory needs to contain <code>theme/&lt;name&gt;/&lt;type&gt;/messages</code>.
     */
    @Parameter
    private List<File> additionalResourceDirectories = new ArrayList<>();

    @Override
    public void execute() throws MojoExecutionException {
        List<File> roots = new ArrayList<>();
        for (Resource resource : mavenProject.getResources()) {
            roots.add(new File(resource.getDirectory()));
        }
        roots.addAll(additionalResourceDirectories);

        Map<String, Set<String>> localesByType = new TreeMap<>();
        for (File root : roots) {
            collect(root.toPath().resolve("theme"), localesByType);
        }

        for (Map.Entry<String, Set<String>> entry : localesByType.entrySet()) {
            write(entry.getKey(), entry.getValue());
        }
    }

    /**
     * Number of path elements of a message file relative to the <code>theme</code> directory:
     * <code>&lt;name&gt;/&lt;type&gt;/messages/messages_&lt;locale&gt;.properties</code>.
     */
    private static final int MESSAGES_FILE_PATH_ELEMENTS = 4;

    private static final int THEME_TYPE_INDEX = 1;

    private static final int MESSAGES_DIRECTORY_INDEX = 2;

    private void collect(Path themeRoot, Map<String, Set<String>> localesByType) throws MojoExecutionException {
        if (!Files.isDirectory(themeRoot)) {
            return;
        }
        try (Stream<Path> files = Files.walk(themeRoot)) {
            for (Path file : files.filter(Files::isRegularFile).collect(Collectors.toList())) {
                Matcher matcher = MESSAGES_FILE.matcher(file.getFileName().toString());
                if (!matcher.matches()) {
                    continue;
                }
                // Fail early if the layout changes, as otherwise locales would silently go missing.
                Path relative = themeRoot.relativize(file);
                if (relative.getNameCount() != MESSAGES_FILE_PATH_ELEMENTS
                        || !relative.getName(MESSAGES_DIRECTORY_INDEX).toString().equals("messages")) {
                    throw new MojoExecutionException("Unexpected location of " + file
                            + ", message files are expected in theme/<name>/<type>/messages/");
                }
                String type = relative.getName(THEME_TYPE_INDEX).toString();
                localesByType.computeIfAbsent(type, k -> new TreeSet<>()).add(toLocale(matcher.group(1)));
            }
        } catch (IOException e) {
            throw new MojoExecutionException("Unable to scan " + themeRoot, e);
        }
    }

    /**
     * Converts the suffix of a message file to the locale used in the <code>locales</code> property.
     * Simplified and Traditional Chinese keep the legacy codes <code>zh-CN</code> and <code>zh-TW</code> that are
     * stored in existing realms and users.
     */
    static String toLocale(String suffix) {
        switch (suffix) {
            case "zh_Hans":
                return "zh-CN";
            case "zh_Hant":
                return "zh-TW";
            default:
                return suffix.replace('_', '-');
        }
    }

    private static Properties load(Path file) throws IOException {
        Properties properties = new Properties();
        try (InputStream in = Files.newInputStream(file)) {
            properties.load(in);
        }
        return properties;
    }

    private void write(String type, Set<String> found) throws MojoExecutionException {
        Set<String> locales = new TreeSet<>(found);
        locales.add("en");
        if (locales.size() == 1) {
            // no translations present, for example when community translations are skipped
            return;
        }
        Path properties = outputDirectory.toPath().resolve("theme/base").resolve(type).resolve("theme.properties");
        try {
            Files.createDirectories(properties.getParent());
            for (Resource resource : mavenProject.getResources()) {
                Path source = Path.of(resource.getDirectory(), "theme", "base", type, "theme.properties");
                if (Files.isRegularFile(source) && load(source).containsKey(LOCALES)) {
                    throw new MojoExecutionException("The theme.properties of base/" + type
                            + " must not define '" + LOCALES + "', as it is generated from the message files");
                }
            }
            // start from the copy in the output directory, which replaces the value of a previous run
            Properties themeProperties = Files.exists(properties) ? load(properties) : new Properties();
            themeProperties.setProperty(LOCALES, String.join(",", locales));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            themeProperties.store(out, null);
            // store() adds a timestamp comment, which would make the build output non-reproducible
            Files.writeString(properties, out.toString(StandardCharsets.ISO_8859_1).lines()
                    .filter(line -> !line.startsWith("#"))
                    .collect(Collectors.joining("\n", "", "\n")), StandardCharsets.ISO_8859_1);
        } catch (IOException e) {
            throw new MojoExecutionException("Unable to write " + properties, e);
        }
        getLog().info("Generated locales for base/" + type + ": " + String.join(",", locales));
    }
}
