/*
 * Copyright 2026 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.checker;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.checkerframework.framework.source.SourceChecker;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LogValuesCheckerTest {

    @TempDir
    Path temporaryDirectory;

    @Test
    void rejectsRawString() throws Exception {
        assertRejected("logger.debugf(\"Client %s\", clientId);");
    }

    @Test
    void rejectsRawStringAfterThrowable() throws Exception {
        assertRejected("logger.warnf(new Exception(), \"Client %s\", clientId);");
    }

    @Test
    void rejectsOtherCharSequence() throws Exception {
        assertRejected("CharSequence value = clientId; logger.infof(\"Client %s\", value);");
    }

    @Test
    void acceptsQuotedAndLiteralValues() throws Exception {
        Compilation result = compile("""
                logger.debugf("Client %s", LogValues.quote(clientId));
                logger.infof("Client %s", "fixed-value");
                logger.warnf(new Exception(), "Count %s", 42);
                """, true);
        assertEquals(0, result.exitCode(), result.output());
    }

    @Test
    void doesNotCheckClassesWithoutOptIn() throws Exception {
        Compilation result = compile("logger.debugf(\"Client %s\", clientId);", false);
        assertEquals(0, result.exitCode(), result.output());
    }

    private void assertRejected(String statement) throws Exception {
        Compilation result = compile(statement, true);
        assertEquals(1, result.exitCode(), result.output());
        assertTrue(result.output().contains("[log.value.unquoted]"), result.output());
    }

    private Compilation compile(String statement, boolean checked)
            throws IOException, InterruptedException, URISyntaxException {
        Path sources = Files.createDirectories(temporaryDirectory.resolve("sources"));
        Path classes = Files.createDirectories(temporaryDirectory.resolve("classes"));
        Path logValues = Files.writeString(sources.resolve("LogValues.java"), """
                package org.keycloak.common.util;
                public class LogValues {
                    public static CharSequence quote(String value) { return value; }
                }
                """);
        Path logger = Files.writeString(sources.resolve("Logger.java"), """
                package org.jboss.logging;
                public class Logger {
                    public void debugf(String format, Object... args) {}
                    public void infof(String format, Object... args) {}
                    public void warnf(String format, Object... args) {}
                    public void warnf(Throwable cause, String format, Object... args) {}
                }
                """);
        Path snippet = Files.writeString(sources.resolve("Snippet.java"), """
                import org.keycloak.common.util.LogValues;
                import org.jboss.logging.Logger;
                class Snippet {
                    void check(Logger logger, String clientId) {
                """ + statement + "\n" + """
                    }
                }
                """);

        String processorPath = Path.of(LogValuesChecker.class.getProtectionDomain()
                .getCodeSource().getLocation().toURI()) + System.getProperty("path.separator")
                + Path.of(SourceChecker.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "javac").toString());
        for (String javacPackage : List.of("api", "code", "file", "main", "model", "parser", "processing", "tree", "util")) {
            command.add("-J--add-exports=jdk.compiler/com.sun.tools.javac." + javacPackage + "=ALL-UNNAMED");
        }
        command.add("-J--add-opens=jdk.compiler/com.sun.tools.javac.comp=ALL-UNNAMED");
        command.addAll(List.of("-cp", processorPath, "-processorpath", processorPath,
                "-processor", LogValuesChecker.class.getName(),
                "-AlogValuesClasses=" + (checked ? "Snippet" : "Other"),
                "-d", classes.toString(), logValues.toString(), logger.toString(), snippet.toString()));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        return new Compilation(process.waitFor(), output);
    }

    private record Compilation(int exitCode, String output) {}
}
