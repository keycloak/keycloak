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

package org.keycloak.timer.basic;

import java.util.Timer;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

public class BasicTimerProviderTest {

    private final Timer timer = new Timer(true);
    private final BasicTimerProvider provider = new BasicTimerProvider(null, timer, 0, new BasicTimerProviderFactory());

    @AfterEach
    public void cancelTimer() {
        timer.cancel();
    }

    @Test
    public void failingTaskDoesNotStopTheTimer() throws InterruptedException {
        CountDownLatch failures = new CountDownLatch(2);
        CountDownLatch otherTaskRunsAfterFailure = new CountDownLatch(1);

        provider.schedule(() -> {
            if (failures.getCount() < 2) {
                otherTaskRunsAfterFailure.countDown();
            }
        }, 10, "other");
        provider.schedule(() -> {
            failures.countDown();
            throw new IllegalStateException("expected");
        }, 10, "failing");

        assertTrue(otherTaskRunsAfterFailure.await(5, TimeUnit.SECONDS), "other task no longer runs after a task has failed");
        assertTrue(failures.await(5, TimeUnit.SECONDS), "failing task is not run again");
    }
}
