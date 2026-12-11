package org.keycloak.models.sessions.infinispan.transaction;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

import org.keycloak.models.RefreshTokenReuseException;

import org.infinispan.commons.util.concurrent.AggregateCompletionStage;
import org.infinispan.commons.util.concurrent.CompletionStages;
import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class DefaultInfinispanTransactionProviderTest {

    @Test
    public void databaseFailureWaitsForOutstandingCacheWrite() throws Exception {
        RuntimeException databaseFailure = new RuntimeException("database failed");
        CompletableFuture<Void> cacheWrite = new CompletableFuture<>();
        AggregateCompletionStage<Void> stage = CompletionStages.aggregateCompletionStage();
        stage.dependsOn(cacheWrite);

        CompletableFuture<Throwable> outcome = CompletableFuture.supplyAsync(() ->
                assertThrows(RuntimeException.class, () -> DefaultInfinispanTransactionProvider.commitDatabaseAndPublishCacheUpdates(
                        () -> { throw databaseFailure; }, List.of(), List.of(), stage)));
        try {
            assertThrows(TimeoutException.class, () -> outcome.get(100, TimeUnit.MILLISECONDS));
        } finally {
            cacheWrite.complete(null);
        }
        assertSame(databaseFailure, outcome.get(5, TimeUnit.SECONDS));
    }

    @Test
    public void databaseFailureRemainsPrimaryWhenCacheAlsoFails() {
        RuntimeException databaseFailure = new RuntimeException("database failed");
        RuntimeException cacheFailure = new RuntimeException("cache failed");
        AggregateCompletionStage<Void> stage = CompletionStages.aggregateCompletionStage();
        stage.dependsOn(CompletableFuture.failedFuture(cacheFailure));

        RuntimeException thrown = assertThrows(RuntimeException.class,
                () -> DefaultInfinispanTransactionProvider.commitDatabaseAndPublishCacheUpdates(
                        () -> { throw databaseFailure; }, List.of(), List.of(), stage));

        assertSame(databaseFailure, thrown);
        assertSame(cacheFailure, thrown.getSuppressed()[0].getCause());
    }

    @Test
    public void cacheReplayFailureIsPropagatedDirectly() {
        RefreshTokenReuseException replay = new RefreshTokenReuseException();
        AggregateCompletionStage<Void> stage = CompletionStages.aggregateCompletionStage();
        stage.dependsOn(CompletableFuture.failedFuture(replay));

        assertSame(replay, assertThrows(RefreshTokenReuseException.class,
                () -> DefaultInfinispanTransactionProvider.commitDatabaseAndPublishCacheUpdates(
                        () -> { }, List.of(), List.of(), stage)));
    }

    @Test
    public void currentCacheUpdateRunsOnlyAfterDatabaseCommit() {
        AtomicBoolean databaseCommitted = new AtomicBoolean();
        AtomicBoolean cachePublished = new AtomicBoolean();
        NonBlockingTransaction transaction = cacheUpdate(() -> {
            assertTrue(databaseCommitted.get());
            cachePublished.set(true);
        });

        DefaultInfinispanTransactionProvider.commitDatabaseAndPublishCacheUpdates(
                () -> databaseCommitted.set(true), List.of(transaction), List.of(), CompletionStages.aggregateCompletionStage());

        assertTrue(cachePublished.get());
    }

    @Test
    public void databaseFailureSkipsCurrentCacheUpdateButPublishesPreparedUpdate() {
        RuntimeException failure = new RuntimeException("database failed");
        AtomicBoolean currentPublished = new AtomicBoolean();
        AtomicBoolean preparedPublished = new AtomicBoolean();

        assertSame(failure, assertThrows(RuntimeException.class,
                () -> DefaultInfinispanTransactionProvider.commitDatabaseAndPublishCacheUpdates(
                        () -> { throw failure; }, List.of(cacheUpdate(() -> currentPublished.set(true))),
                        List.of(cacheUpdate(() -> preparedPublished.set(true))), CompletionStages.aggregateCompletionStage())));

        assertFalse(currentPublished.get());
        assertTrue(preparedPublished.get());
    }

    @Test
    public void preparedCacheUpdateWaitsUntilAfterMainTransactionCommit() {
        AtomicBoolean databaseUpdated = new AtomicBoolean();
        AtomicBoolean cachePublished = new AtomicBoolean();
        DefaultInfinispanTransactionProvider provider = new DefaultInfinispanTransactionProvider(null);
        provider.registerTransaction(new NonBlockingTransaction() {
            @Override
            public boolean supportsLockingDatabaseEntities() {
                return true;
            }

            @Override
            public boolean lockDatabaseEntities() {
                return true;
            }

            @Override
            public void asyncCommit(AggregateCompletionStage<Void> stage, java.util.function.Consumer<DatabaseUpdate> databaseUpdates) {
                databaseUpdates.accept(session -> databaseUpdated.set(true));
            }

            @Override
            public void asyncPostDatabaseCommit(AggregateCompletionStage<Void> stage) {
                cachePublished.set(true);
            }

            @Override
            public void asyncRollback(AggregateCompletionStage<Void> stage) {
            }
        });
        provider.begin();
        provider.prepareStep();

        assertTrue(databaseUpdated.get());
        assertFalse(cachePublished.get());

        provider.commit();

        assertTrue(cachePublished.get());
    }

    @Test
    public void schedulingFailureWaitsForAlreadyStartedCacheWrite() throws Exception {
        RuntimeException failure = new RuntimeException("scheduling failed");
        CompletableFuture<Void> cacheWrite = new CompletableFuture<>();
        DefaultInfinispanTransactionProvider provider = new DefaultInfinispanTransactionProvider(null);
        provider.registerTransaction(new NonBlockingTransaction() {
            @Override
            public void asyncCommit(AggregateCompletionStage<Void> stage, java.util.function.Consumer<DatabaseUpdate> databaseUpdates) {
                stage.dependsOn(cacheWrite);
            }

            @Override
            public void asyncRollback(AggregateCompletionStage<Void> stage) {
            }
        });
        provider.registerTransaction(new NonBlockingTransaction() {
            @Override
            public void asyncCommit(AggregateCompletionStage<Void> stage, java.util.function.Consumer<DatabaseUpdate> databaseUpdates) {
                throw failure;
            }

            @Override
            public void asyncRollback(AggregateCompletionStage<Void> stage) {
            }
        });
        provider.begin();

        CompletableFuture<Throwable> outcome = CompletableFuture.supplyAsync(() -> assertThrows(RuntimeException.class, provider::commit));
        try {
            assertThrows(TimeoutException.class, () -> outcome.get(100, TimeUnit.MILLISECONDS));
        } finally {
            cacheWrite.complete(null);
        }
        assertSame(failure, outcome.get(5, TimeUnit.SECONDS));
    }

    private static NonBlockingTransaction cacheUpdate(Runnable publish) {
        return new NonBlockingTransaction() {
            @Override
            public void asyncCommit(AggregateCompletionStage<Void> stage, java.util.function.Consumer<DatabaseUpdate> databaseUpdates) {
            }

            @Override
            public void asyncRollback(AggregateCompletionStage<Void> stage) {
            }

            @Override
            public void asyncPostDatabaseCommit(AggregateCompletionStage<Void> stage) {
                publish.run();
            }
        };
    }
}
