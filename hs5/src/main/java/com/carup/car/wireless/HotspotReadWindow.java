package com.carup.car.wireless;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.LongSupplier;

final class HotspotReadWindow {
    private HotspotReadWindow() {}

    static boolean retryable(String reason) {
        return "not_ready".equals(reason) || "call_timeout".equals(reason)
                || "executor_busy".equals(reason);
    }

    static <T> T await(Future<T> task, long deadline, LongSupplier clock)
            throws InterruptedException, ExecutionException, TimeoutException {
        long start = clock.getAsLong();
        long budget = Math.min(20_000L, deadline - start);
        try {
            if (budget <= 0) throw new TimeoutException();
            T value = task.get(budget, TimeUnit.MILLISECONDS);
            if (clock.getAsLong() - start >= budget) throw new TimeoutException();
            return value;
        } catch (InterruptedException interrupted) {
            task.cancel(true);
            Thread.currentThread().interrupt();
            throw interrupted;
        } catch (TimeoutException timeout) {
            task.cancel(true);
            throw timeout;
        }
    }
}
