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

package org.keycloak.services.scheduled;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;

import org.keycloak.cluster.ClusterProvider;
import org.keycloak.cluster.ExecutionResult;
import org.keycloak.models.KeycloakSession;
import org.keycloak.timer.ScheduledTask;

import org.junit.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;

/**
 * The cluster-wide lock of a scheduled task is keyed by {@link ScheduledTask#getTaskName()},
 * so that two tasks of the same class with different names do not exclude each other.
 */
public class ClusterAwareScheduledTaskRunnerTest {

    private static final long INTERVAL_MILLIS = 60_000;

    // Lock keys in the order in which they were requested
    private final List<String> requestedKeys = new ArrayList<>();
    // Lock keys that are held right now, as they would be in the cluster
    private final Set<String> heldKeys = new HashSet<>();
    private final List<String> executedTasks = new ArrayList<>();

    private final KeycloakSession session = createSession();

    @Test
    public void lockKeyIsTheTaskName() {
        runner(new NamedTask("first")).runTask(session);

        assertThat(requestedKeys, contains("first"));
        assertThat(executedTasks, contains("first"));
    }

    @Test
    public void lockKeyDefaultsToTheSimpleClassName() {
        runner(new UnnamedTask()).runTask(session);

        assertThat(requestedKeys, contains("UnnamedTask"));
        assertThat(executedTasks, contains("UnnamedTask"));
    }

    @Test
    public void tasksOfTheSameClassWithDifferentNamesDoNotShareTheLock() {
        ClusterAwareScheduledTaskRunner second = runner(new NamedTask("second"));
        // The second task becomes due while the first one is still running and holds its lock
        ClusterAwareScheduledTaskRunner first = runner(new NamedTask("first", () -> second.runTask(session)));

        first.runTask(session);

        assertThat(executedTasks, contains("first", "second"));
    }

    private ClusterAwareScheduledTaskRunner runner(ScheduledTask task) {
        return new ClusterAwareScheduledTaskRunner(null, task, INTERVAL_MILLIS);
    }

    private KeycloakSession createSession() {
        ClusterProvider cluster = stub(ClusterProvider.class, "executeIfNotExecuted", args -> {
            String taskKey = (String) args[0];
            requestedKeys.add(taskKey);
            if (!heldKeys.add(taskKey)) {
                return ExecutionResult.notExecuted();
            }
            try {
                return ExecutionResult.executed(((Callable<?>) args[2]).call());
            } finally {
                heldKeys.remove(taskKey);
            }
        });

        return stub(KeycloakSession.class, "getProvider", args -> ClusterProvider.class.equals(args[0]) ? cluster : null);
    }

    @SuppressWarnings("unchecked")
    private static <T> T stub(Class<T> type, String methodName, Invocation invocation) {
        return (T) Proxy.newProxyInstance(ClusterAwareScheduledTaskRunnerTest.class.getClassLoader(), new Class<?>[] { type },
                (proxy, method, args) -> {
                    if (methodName.equals(method.getName())) {
                        return invocation.invoke(args);
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    private interface Invocation {
        Object invoke(Object[] args) throws Exception;
    }

    private class NamedTask implements ScheduledTask {

        private final String name;
        private final Runnable whileRunning;

        NamedTask(String name) {
            this(name, () -> {});
        }

        NamedTask(String name, Runnable whileRunning) {
            this.name = name;
            this.whileRunning = whileRunning;
        }

        @Override
        public void run(KeycloakSession session) {
            executedTasks.add(name);
            whileRunning.run();
        }

        @Override
        public String getTaskName() {
            return name;
        }
    }

    private class UnnamedTask implements ScheduledTask {

        @Override
        public void run(KeycloakSession session) {
            executedTasks.add(getTaskName());
        }
    }
}
