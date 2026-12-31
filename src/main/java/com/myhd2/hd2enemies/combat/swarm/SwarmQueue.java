package com.myhd2.hd2enemies.combat.swarm;

import java.util.ArrayDeque;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static com.myhd2.hd2enemies.combat.swarm.SwarmPlanner.*;

/** Single owner on the level thread. Workers get only a closed-over Snapshot. */
final class SwarmQueue implements AutoCloseable {
    enum Mode {
        OFF, SYNC, ASYNC;

        static Mode setting() {
            return switch (System.getProperty("hd2enemies.swarm", "async").toLowerCase(Locale.ROOT)) {
                case "off" -> OFF;
                case "async" -> ASYNC;
                default -> SYNC;
            };
        }
    }

    private static final AtomicLong NEXT = new AtomicLong();
    static final int MAX_OUTSTANDING = 4;
    private static final long TIMEOUT = 6;
    private static final int BACKOFF = 40;
    private static final int SYNC_LIMIT = 12;

    final long generation = NEXT.incrementAndGet();
    private final Mode mode;
    private final ThreadPoolExecutor workers;
    private final ArrayDeque<Job> pending = new ArrayDeque<>(MAX_OUTSTANDING);
    private boolean closed;
    private long lastSubmit = Long.MIN_VALUE;
    private long retryAt = Long.MIN_VALUE;
    private int peak;
    private long submitted, failures, timeouts, fallback, rejected;

    private static final class Job extends FutureTask<Plan> {
        final Snapshot request;
        volatile boolean published;
        @Override protected void done() { published = true; }
        Job(Snapshot request) {
            super(() -> SwarmPlanner.solve(request));
            this.request = request;
        }
    }

    SwarmQueue(Mode mode) {
        this.mode = mode;
        if (mode == Mode.ASYNC) {
            long tag = generation;
            workers = new ThreadPoolExecutor(2, 2, 15, TimeUnit.SECONDS, new ArrayBlockingQueue<>(2),
                    task -> {
                        Thread worker = new Thread(null,task, "hd2-swarm-" + tag,0L,false);
                        worker.setDaemon(true);
                        return worker;
                    });
            workers.allowCoreThreadTimeOut(true);
        } else {
            workers = null;
        }
    }

    boolean enabled() { return !closed && mode != Mode.OFF; }

    boolean backedOff(long now) { return now < retryAt; }

    boolean submit(Snapshot request) {
        long now = request.tick();
        if (!enabled() || generation != request.generation() || lastSubmit == now
                || pending.stream().anyMatch(q -> q.request.target().equals(request.target()))) return false;
        lastSubmit = now;
        if (pending.size() >= MAX_OUTSTANDING) {
            retryAt = now + BACKOFF;
            rejected++;
            return false;
        }
        // Never fall back to synchronous main-thread BFS when ASYNC mode is backed off;
        // defer until backoff expires while existing movement leases continue smoothly.
        if (mode == Mode.ASYNC && backedOff(now)) {
            rejected++;
            return false;
        }
        boolean sync = mode == Mode.SYNC;
        Job job = new Job(request);
        if (sync) {
            job.run();
        } else {
            try {
                workers.execute(job);
            } catch (RejectedExecutionException full) {
                rejected++;
                retryAt = now + BACKOFF;
                return false;
            }
        }
        pending.addLast(job);
        submitted++;
        peak = Math.max(peak,pending.size());
        return true;
    }

    /** Never wait on a future. Expired work is discarded even if it has finished. */
    Plan poll(long now) {
        for (var it = pending.iterator(); it.hasNext();) {
            Job job = it.next();
            if (now - job.request.tick() > TIMEOUT) {
                job.cancel(true);
                if (workers != null) workers.remove(job);
                it.remove();
                timeouts++;
                retryAt = now + BACKOFF;
                continue;
            }
            if (!job.published) continue; // done() only runs after FutureTask leaves COMPLETING.
            it.remove();
            if (job.state() == java.util.concurrent.Future.State.SUCCESS) return job.resultNow();
            failures++;
            retryAt = now + BACKOFF;
        }
        return null;
    }

    void forget(UUID target) {
        pending.removeIf(job -> {
            if (!target.equals(job.request.target())) return false;
            job.cancel(true);
            if (workers != null) workers.remove(job);
            return true;
        });
    }

    int pending() { return pending.size(); }
    boolean stopped() { return closed && (workers == null || workers.isTerminated()); }

    String describe() {
        return "swarm=" + mode + " queued=" + pending.size() + "/" + peak + " submitted=" + submitted
                + " rejected=" + rejected + " expired=" + timeouts + " failures=" + failures
                + " syncFallback=" + fallback;
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        for (Job job : pending) job.cancel(true);
        pending.clear();
        if (workers != null) workers.shutdownNow();
    }
}
