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

class InfinispanRemoveResultCheckerTest {

    @TempDir
    Path temporaryDirectory;

    @Test
    void flagsUnconditionalRemoveResult() throws Exception {
        assertRejected("String value = cache.remove(\"code\");");
    }

    @Test
    void flagsConditionalRemoveResult() throws Exception {
        assertRejected("boolean removed = cache.remove(\"code\", \"value\");");
    }

    @Test
    void flagsRemoteVersionedRemoveResult() throws Exception {
        assertRejected("boolean removed = remote.removeWithVersion(\"code\", 1L);");
    }

    @Test
    void permitsIgnoredResultsAndUnrelatedMaps() throws Exception {
        Compilation result = compile("""
                cache.remove("code");
                cache.remove("code", "value");
                remote.removeWithVersion("code", 1L);
                java.util.Map<String, String> map = new java.util.HashMap<>();
                String removed = map.remove("code");
                """);
        assertEquals(0, result.exitCode(), result.output());
    }

    @Test
    void permitsVoidTargetedCleanupLambdas() throws Exception {
        Compilation result = compile("""
                java.util.function.Consumer<String> cleanup = key -> cache.remove(key);
                java.util.function.BiConsumer<String, String> conditionalCleanup = (key, value) -> cache.remove(key, value);
                java.util.function.Consumer<String> remoteCleanup = key -> remote.removeWithVersion(key, 1L);
                """);
        assertEquals(0, result.exitCode(), result.output());
    }

    @Test
    void flagsValueReturningLambda() throws Exception {
        assertRejected("java.util.function.Function<String, String> removal = key -> cache.remove(key);");
    }

    @Test
    void flagsValueReturningMethodReferences() throws Exception {
        assertRejected("java.util.function.Function<String, String> removal = cache::remove;");
        assertRejected("java.util.function.BiFunction<String, String, Boolean> conditionalRemoval = cache::remove;");
        assertRejected("java.util.function.BiFunction<String, Long, Boolean> remoteRemoval = remote::removeWithVersion;");
    }

    @Test
    void permitsVoidTargetedCleanupMethodReferences() throws Exception {
        Compilation result = compile("""
                java.util.function.Consumer<String> cleanup = cache::remove;
                java.util.function.BiConsumer<String, String> conditionalCleanup = cache::remove;
                java.util.function.BiConsumer<String, Long> remoteCleanup = remote::removeWithVersion;
                java.util.function.Function<String, String> mapRemoval = new java.util.HashMap<String, String>()::remove;
                """);
        assertEquals(0, result.exitCode(), result.output());
    }

    @Test
    void flagsConsumedAsyncRemoveResults() throws Exception {
        assertRejected("String removed = cache.removeAsync(\"code\").join();");
        assertRejected("boolean removed = cache.removeAsync(\"code\", \"value\").join();");
        assertRejected("boolean removed = remote.removeWithVersionAsync(\"code\", 1L).join();");
        assertRejected("cache.removeAsync(\"code\").thenApply(value -> value != null);");
        assertRejected("cache.removeAsync(\"code\").whenComplete((value, error) -> System.out.println(value));");
        assertRejected("java.util.concurrent.CompletableFuture<String> removal = cache.removeAsync(\"code\"); String removed = removal.join();");
        assertRejected("java.util.concurrent.CompletableFuture<String> removal = cache.removeAsync(\"code\"); removal.whenComplete((value, error) -> System.out.println(value));");
        assertRejected("java.util.function.Function<String, java.util.concurrent.CompletableFuture<String>> removal = cache::removeAsync;");
        assertRejected("java.util.function.BiFunction<String, Long, java.util.concurrent.CompletableFuture<Boolean>> removal = remote::removeWithVersionAsync;");
    }

    @Test
    void permitsAsyncCompletionWithoutUsingRemoveResult() throws Exception {
        Compilation result = compile("""
                cache.removeAsync("code").whenComplete((removed, error) -> {
                    if (error != null) System.out.println(error);
                });
                cache.removeAsync("code").thenRun(() -> System.out.println("done"));
                cache.removeAsync("code").join();
                java.util.concurrent.CompletableFuture<String> removal = cache.removeAsync("code");
                removal.whenComplete((removed, error) -> {
                    if (error != null) System.out.println(error);
                });
                java.util.function.Consumer<String> cleanup = cache::removeAsync;
                """);
        assertEquals(0, result.exitCode(), result.output());
    }

    private void assertRejected(String statement) throws Exception {
        Compilation result = compile(statement);
        assertEquals(1, result.exitCode(), result.output());
        assertTrue(result.output().contains("[infinispan.remove.result]"), result.output());
    }

    private Compilation compile(String statement) throws IOException, InterruptedException, URISyntaxException {
        Path sources = Files.createDirectories(temporaryDirectory.resolve("sources"));
        Path classes = Files.createDirectories(temporaryDirectory.resolve("classes"));
        Path basicCache = Files.writeString(sources.resolve("BasicCache.java"), """
                package org.infinispan.commons.api;
                public interface BasicCache<K, V> {
                    V remove(Object key);
                    boolean remove(Object key, Object expected);
                    java.util.concurrent.CompletableFuture<V> removeAsync(Object key);
                    java.util.concurrent.CompletableFuture<Boolean> removeAsync(Object key, Object expected);
                }
                """);
        Path remoteCache = Files.writeString(sources.resolve("RemoteCache.java"), """
                package org.infinispan.client.hotrod;
                public interface RemoteCache<K, V> extends org.infinispan.commons.api.BasicCache<K, V> {
                    boolean removeWithVersion(K key, long version);
                    java.util.concurrent.CompletableFuture<Boolean> removeWithVersionAsync(K key, long version);
                }
                """);
        Path snippet = Files.writeString(sources.resolve("Snippet.java"), """
                import org.infinispan.commons.api.BasicCache;
                import org.infinispan.client.hotrod.RemoteCache;
                class Snippet {
                    void check(BasicCache<String, String> cache, RemoteCache<String, String> remote) {
                """ + statement + """
                    }
                }
                """);

        String processorPath = Path.of(InfinispanRemoveResultChecker.class.getProtectionDomain()
                .getCodeSource().getLocation().toURI()) + System.getProperty("path.separator")
                + Path.of(SourceChecker.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "javac").toString());
        for (String javacPackage : List.of("api", "code", "file", "main", "model", "parser", "processing", "tree", "util")) {
            command.add("-J--add-exports=jdk.compiler/com.sun.tools.javac." + javacPackage + "=ALL-UNNAMED");
        }
        command.add("-J--add-opens=jdk.compiler/com.sun.tools.javac.comp=ALL-UNNAMED");
        command.addAll(List.of("-cp", processorPath, "-processorpath", processorPath,
                "-processor", InfinispanRemoveResultChecker.class.getName(), "-d", classes.toString(),
                basicCache.toString(), remoteCache.toString(), snippet.toString()));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        return new Compilation(process.waitFor(), output);
    }

    private record Compilation(int exitCode, String output) {}
}
