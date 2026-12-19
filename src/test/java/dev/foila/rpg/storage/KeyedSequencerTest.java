package dev.foila.rpg.storage;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

class KeyedSequencerTest {

    @Test
    void sameKeyRunsStrictlyInSubmissionOrderEvenOnAParallelPool() throws Exception {
        KeyedSequencer<UUID> seq = new KeyedSequencer<>();
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            UUID key = UUID.randomUUID();
            List<Integer> order = new CopyOnWriteArrayList<>();
            AtomicInteger running = new AtomicInteger();
            AtomicInteger maxRunning = new AtomicInteger();
            CompletableFuture<?>[] all = new CompletableFuture[200];
            for (int i = 0; i < all.length; i++) {
                int n = i;
                all[i] = seq.submit(key, () -> CompletableFuture.supplyAsync(() -> {
                    maxRunning.accumulateAndGet(running.incrementAndGet(), Math::max);
                    // 讓前面的工作比後面的慢，若沒有串接就一定會亂序
                    sleep((all.length - n) % 3);
                    order.add(n);
                    running.decrementAndGet();
                    return n;
                }, pool));
            }
            CompletableFuture.allOf(all).get(10, TimeUnit.SECONDS);
            for (int i = 0; i < all.length; i++) {
                Assertions.assertEquals(i, order.get(i));
            }
            Assertions.assertEquals(1, maxRunning.get(), "同一個鍵的工作不可同時執行");
            Assertions.assertEquals(0, seq.pendingKeys(), "完成後不應殘留尾端");
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void differentKeysDoNotWaitForEachOther() throws Exception {
        KeyedSequencer<String> seq = new KeyedSequencer<>();
        CompletableFuture<Void> blockA = new CompletableFuture<>();
        CompletableFuture<Void> a = seq.submit("a", () -> blockA);
        CompletableFuture<String> b = seq.submit("b", () -> CompletableFuture.completedFuture("ok"));
        Assertions.assertEquals("ok", b.get(1, TimeUnit.SECONDS));
        Assertions.assertFalse(a.isDone());
        blockA.complete(null);
        a.get(1, TimeUnit.SECONDS);
    }

    @Test
    void laterTaskIsNotStartedUntilEarlierFinishes() {
        KeyedSequencer<String> seq = new KeyedSequencer<>();
        CompletableFuture<Void> first = new CompletableFuture<>();
        AtomicInteger secondStarted = new AtomicInteger();
        seq.submit("k", () -> first);
        CompletableFuture<Integer> second = seq.submit("k", () -> {
            secondStarted.incrementAndGet();
            return CompletableFuture.completedFuture(2);
        });
        Assertions.assertEquals(0, secondStarted.get());
        first.complete(null);
        Assertions.assertEquals(1, secondStarted.get());
        Assertions.assertEquals(2, second.join());
    }

    @Test
    void failureIsReportedToItsOwnFutureAndDoesNotBlockTheChain() throws Exception {
        KeyedSequencer<String> seq = new KeyedSequencer<>();
        CompletableFuture<Object> failed = seq.submit("k",
                () -> CompletableFuture.failedFuture(new IllegalStateException("boom")));
        CompletableFuture<Object> thrown = seq.submit("k", () -> {
            throw new IllegalArgumentException("thrown");
        });
        CompletableFuture<String> after = seq.submit("k", () -> CompletableFuture.completedFuture("after"));

        ExecutionException e1 = Assertions.assertThrows(ExecutionException.class, failed::get);
        Assertions.assertInstanceOf(IllegalStateException.class, e1.getCause());
        ExecutionException e2 = Assertions.assertThrows(ExecutionException.class, thrown::get);
        Assertions.assertInstanceOf(IllegalArgumentException.class, e2.getCause());
        Assertions.assertEquals("after", after.get(1, TimeUnit.SECONDS));
    }

    @Test
    void drainWaitsForEverythingSubmittedSoFar() throws Exception {
        KeyedSequencer<String> seq = new KeyedSequencer<>();
        CompletableFuture<Void> a = new CompletableFuture<>();
        CompletableFuture<Void> b = new CompletableFuture<>();
        seq.submit("a", () -> a);
        seq.submit("b", () -> b);
        CompletableFuture<Void> drained = seq.drain();
        a.complete(null);
        Assertions.assertFalse(drained.isDone());
        b.complete(null);
        drained.get(1, TimeUnit.SECONDS);
    }

    @Test
    void concurrentSubmittersStillGetOneAtATime() throws Exception {
        KeyedSequencer<String> seq = new KeyedSequencer<>();
        ExecutorService submitters = Executors.newFixedThreadPool(8);
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            AtomicInteger running = new AtomicInteger();
            AtomicInteger maxRunning = new AtomicInteger();
            List<CompletableFuture<Integer>> results = new CopyOnWriteArrayList<>();
            CountDownLatch go = new CountDownLatch(1);
            for (int t = 0; t < 8; t++) {
                submitters.execute(() -> {
                    await(go);
                    for (int i = 0; i < 50; i++) {
                        results.add(seq.submit("k", () -> CompletableFuture.supplyAsync(() -> {
                            maxRunning.accumulateAndGet(running.incrementAndGet(), Math::max);
                            running.decrementAndGet();
                            return 1;
                        }, pool)));
                    }
                });
            }
            go.countDown();
            submitters.shutdown();
            Assertions.assertTrue(submitters.awaitTermination(5, TimeUnit.SECONDS));
            CompletableFuture.allOf(results.toArray(CompletableFuture[]::new)).get(10, TimeUnit.SECONDS);
            Assertions.assertEquals(400, results.size());
            Assertions.assertEquals(1, maxRunning.get());
        } finally {
            pool.shutdownNow();
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
