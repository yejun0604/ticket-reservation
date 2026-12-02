package com.yejun.ticketreservation.support;

import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

public abstract class ConcurrencyTestSupport extends SecurityIntegrationTestSupport {

    protected <A, B> RaceResult<A, B> runOrdered(Runnable acquireFirstLock, Supplier<A> firstOperation,
                                                   Supplier<B> secondOperation) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch secondStarted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger firstPid = new AtomicInteger();
        AtomicInteger secondPid = new AtomicInteger();

        try {
            Future<A> first = executor.submit(() -> transaction().execute(status -> {
                firstPid.set(backendPid());
                acquireFirstLock.run();
                locked.countDown();
                await(release);
                return firstOperation.get();
            }));
            await(locked);

            Future<B> second = executor.submit(() -> transaction().execute(status -> {
                secondPid.set(backendPid());
                secondStarted.countDown();
                return secondOperation.get();
            }));
            await(secondStarted);
            assertThat(firstPid.get()).isNotEqualTo(secondPid.get());
            awaitDatabaseLock(firstPid.get(), secondPid.get(), second);
            release.countDown();
            return new RaceResult<>(outcome(first), outcome(second));
        } finally {
            release.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(25, TimeUnit.SECONDS))
                    .as("Worker transactions have finished before fixture cleanup").isTrue();
        }
    }

    private TransactionTemplate transaction() {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setTimeout(20);
        return template;
    }

    private int backendPid() {
        return jdbc.queryForObject("select pg_backend_pid()", Integer.class);
    }

    private void awaitDatabaseLock(int blockerPid, int waitingPid, Future<?> waiting) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(8).toNanos();
        while (System.nanoTime() < deadline && !waiting.isDone()) {
            Boolean blocked = jdbc.queryForObject("select ? = any(pg_blocking_pids(?))",
                    Boolean.class, blockerPid, waitingPid);
            if (Boolean.TRUE.equals(blocked)) {
                return;
            }
            Thread.sleep(25);
        }
        throw new AssertionError("Second transaction did not wait on the first transaction's PostgreSQL lock");
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(15, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Test coordination timed out");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Test coordination interrupted", e);
        }
    }

    private static <T> Outcome<T> outcome(Future<T> future) throws Exception {
        try {
            return new Outcome<>(future.get(25, TimeUnit.SECONDS), null);
        } catch (ExecutionException e) {
            return new Outcome<>(null, e.getCause());
        }
    }

    public record Outcome<T>(T value, Throwable failure) {}

    public record RaceResult<A, B>(Outcome<A> first, Outcome<B> second) {}
}
