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

package org.keycloak.models.sessions.infinispan.transaction;

import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

import org.keycloak.common.util.NonRetryableException;
import org.keycloak.common.util.Retry;
import org.keycloak.models.AbstractKeycloakTransaction;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionTask;
import org.keycloak.models.KeycloakTransaction;
import org.keycloak.models.utils.KeycloakModelUtils;

import org.infinispan.commons.util.concurrent.AggregateCompletionStage;
import org.infinispan.commons.util.concurrent.CompletionStages;

/**
 * A {@link KeycloakTransaction} that collects {@link NonBlockingTransaction} to commit/rollback in a non-blocking
 * fashion.
 * <p>
 * This class is not thread-safe.
 */
public class DefaultInfinispanTransactionProvider extends AbstractKeycloakTransaction implements InfinispanTransactionProvider {
    private static final Duration UPDATE_TIMEOUT = Duration.of(10, ChronoUnit.SECONDS);
    private static final int UPDATE_BASE_INTERVAL_MILLIS = 1;

    private final List<NonBlockingTransaction> transactionList = new ArrayList<>(4);
    private final List<NonBlockingTransaction> preparedTransactions = new ArrayList<>(2);
    private final KeycloakSession session;

    public DefaultInfinispanTransactionProvider(KeycloakSession session) {
        this.session = session;
    }

    @Override
    public void registerTransaction(NonBlockingTransaction transaction) {
        transactionList.add(Objects.requireNonNull(transaction));
    }

    @Override
    public void close() {
        transactionList.clear();
        preparedTransactions.clear();
    }

    @Override
    protected void commitImpl() {
        final AggregateCompletionStage<Void> stage = CompletionStages.aggregateCompletionStage();
        final DatabaseWrites databaseWrites = new DatabaseWrites();

        // Volatile cache writes start now; persistent cache writes are deferred until the database commits.
        // This does not prevent in-place mutation of cached entities; #53251 addresses that separately.
        RuntimeException schedulingFailure = null;
        for (NonBlockingTransaction transaction : transactionList) {
            try {
                transaction.asyncCommit(stage, databaseWrites);
            } catch (RuntimeException e) {
                schedulingFailure = unwrapNonRetryable(e);
                break;
            }
        }

        try {
            RuntimeException failure = schedulingFailure;
            commitDatabaseAndPublishCacheUpdates(() -> {
                if (failure != null) {
                    throw failure;
                }
                commitDatabaseUpdates(databaseWrites);
            }, transactionList, preparedTransactions, stage);
        } finally {
            preparedTransactions.clear();
        }
    }

    /**
     * During the prepare phase of the current transaction, try to move all database writes to the current JTA transaction.
     * <p>
     * If this is possible, this will prevent additional reads from the database and a separate transaction.
     * Only if rows are modified concurrently, this might fail, which should be a rare exception.
     */
    public void prepareStep() {
        List<NonBlockingTransaction> dbTransactions = new ArrayList<>(1);

        for (NonBlockingTransaction t : transactionList) {
            if (t.supportsLockingDatabaseEntities()) {
                if (t.lockDatabaseEntities()) {
                    dbTransactions.add(t);
                } else {
                    // All DB entities need to be successfully locked. If not, it is not safe to proceed.
                    return;
                }
            }
        }

        if (dbTransactions.isEmpty()) {
            return;
        }

        final AggregateCompletionStage<Void> stage = CompletionStages.aggregateCompletionStage();
        final DatabaseWrites databaseWrites = new DatabaseWrites();

        // The database writes participate in the current JTA transaction. Publish their cache changes only
        // from the after-completion phase, once that transaction has committed.
        dbTransactions.forEach(transaction -> transaction.asyncCommit(stage, databaseWrites));
        databaseWrites.run(session);
        CompletionStages.join(stage.freeze());
        transactionList.removeAll(dbTransactions);
        preparedTransactions.addAll(dbTransactions);

    }

    @Override
    protected void rollbackImpl() {
        final AggregateCompletionStage<Void> stage = CompletionStages.aggregateCompletionStage();
        transactionList.forEach(transaction -> transaction.asyncRollback(stage));
        preparedTransactions.forEach(transaction -> transaction.asyncRollback(stage));
        preparedTransactions.clear();
        CompletionStages.join(stage.freeze());
    }

    private void commitDatabaseUpdates(DatabaseWrites databaseWrites) {
        if (databaseWrites.isEmpty()) {
            return;
        }
        Retry.executeWithBackoff(
                iteration -> KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), databaseWrites),
                UPDATE_TIMEOUT, UPDATE_BASE_INTERVAL_MILLIS);
    }

    static void commitDatabaseAndPublishCacheUpdates(Runnable databaseWrite, List<NonBlockingTransaction> currentTransactions,
                                                     List<NonBlockingTransaction> preparedTransactions, AggregateCompletionStage<Void> stage) {
        RuntimeException failure = null;
        try {
            databaseWrite.run();
        } catch (RuntimeException e) {
            failure = unwrapNonRetryable(e);
        }
        boolean databaseCommitted = failure == null;

        // Prepared writes have already committed in the main JTA transaction, even if a separate write failed.
        for (NonBlockingTransaction transaction : preparedTransactions) {
            try {
                transaction.asyncPostDatabaseCommit(stage);
            } catch (RuntimeException e) {
                failure = combineFailures(failure, e);
            }
        }
        if (databaseCommitted) {
            for (NonBlockingTransaction transaction : currentTransactions) {
                try {
                    transaction.asyncPostDatabaseCommit(stage);
                } catch (RuntimeException e) {
                    failure = combineFailures(failure, e);
                }
            }
        }

        // Drain every started cache write before failure callbacks can remove a client session.
        try {
            CompletionStages.join(stage.freeze());
        } catch (RuntimeException cacheFailure) {
            failure = combineFailures(failure, cacheFailure);
        }
        if (failure != null) {
            throw failure;
        }
    }

    private static RuntimeException combineFailures(RuntimeException first, RuntimeException next) {
        next = unwrapNonRetryable(next);
        if (first == null || first == next) {
            return next;
        }
        if (next instanceof NonRetryableException && !(first instanceof NonRetryableException)) {
            next.addSuppressed(first);
            return next;
        }
        first.addSuppressed(next);
        return first;
    }

    private static RuntimeException unwrapNonRetryable(RuntimeException failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof RuntimeException runtime && cause instanceof NonRetryableException) {
                return runtime;
            }
        }
        return failure;
    }

    private static class DatabaseWrites implements KeycloakSessionTask, Consumer<DatabaseUpdate> {
        private final List<DatabaseUpdate> databaseUpdateList = new ArrayList<>(2);

        boolean isEmpty() {
            return databaseUpdateList.isEmpty();
        }

        @Override
        public void run(KeycloakSession session) {
            databaseUpdateList.forEach(update -> update.write(session));
        }

        @Override
        public void accept(DatabaseUpdate databaseUpdate) {
            databaseUpdateList.add(databaseUpdate);
        }

        @Override
        public String getTaskName() {
            return "Database Update";
        }
    }
}
