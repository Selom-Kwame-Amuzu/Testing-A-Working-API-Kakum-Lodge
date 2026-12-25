package com.kakum.lodge.api.support;

import io.restassured.response.Response;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

/** Runs client calls in parallel so retry and overlap races can be exercised reliably. */
public final class Concurrency {

    private Concurrency() {
    }

    /**
     * Starts every task at the same instant (after all have reached the starting
     * line) and returns their responses in submission order. Bounded waits make
     * a deadlock fail the test instead of hanging the build.
     */
    public static List<Response> runTogether(List<Supplier<Response>> tasks) throws Exception {
        int count = tasks.size();
        CountDownLatch ready = new CountDownLatch(count);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(count);
        try {
            List<Future<Response>> futures = new ArrayList<>();
            for (Supplier<Response> task : tasks) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    if (!start.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Timed out waiting for concurrent start");
                    }
                    return task.get();
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).as("all concurrent tasks ready").isTrue();
            start.countDown();

            List<Response> responses = new ArrayList<>();
            for (int index = 0; index < futures.size(); index++) {
                try {
                    responses.add(futures.get(index).get(15, TimeUnit.SECONDS));
                } catch (TimeoutException ex) {
                    throw new AssertionError(
                            "Concurrent task " + index + " did not complete within 15 seconds", ex);
                } catch (ExecutionException ex) {
                    throw new AssertionError(
                            "Concurrent task " + index + " failed: " + ex.getCause(), ex.getCause());
                }
            }
            return responses;
        } finally {
            pool.shutdownNow();
        }
    }
}
