package org.magnetscope.app;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/** Bounded parallel fan-out for per-item network work inside one source using deadlock-safe shared daemon pools. */
final class ParallelFetch {
    private static final int MAX_GLOBAL_DETAILS = 64;
    /** Non-fair semaphore >= SHARED_POOL so pool threads never park idle holding thread slots in FIFO convoys. */
    private static final Semaphore DETAILS = new Semaphore(MAX_GLOBAL_DETAILS, false);
    private static final long DETAIL_WAIT_MS = 3000;
    private static final ThreadLocal<Consumer<SearchCore.Result>> LIVE = new ThreadLocal<>();
    private static final ThreadLocal<Integer> DEPTH = new ThreadLocal<>();

    /** Primary daemon pool for top-level per-source fan-out. */
    private static final ThreadPoolExecutor SHARED_POOL = createDaemonPool("ms-detail-", MAX_GLOBAL_DETAILS);
    /** Secondary daemon pool for 1-level nested fan-out (e.g. mirror race -> detail pages) so SHARED_POOL never self-starves. */
    private static final ThreadPoolExecutor NESTED_POOL = createDaemonPool("ms-nested-", 32);

    private static ThreadPoolExecutor createDaemonPool(String prefix, int threads) {
        AtomicInteger seq = new AtomicInteger(1);
        ThreadFactory factory = r -> {
            Thread t = new Thread(() -> {
                try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); }
                catch (Throwable ignored) { }
                r.run();
            }, prefix + seq.getAndIncrement());
            t.setDaemon(true);
            return t;
        };
        ThreadPoolExecutor pool = new ThreadPoolExecutor(
            threads, threads, 30L, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), factory);
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    /** Scope a UI callback to the calling worker thread for the duration of one source call. */
    static Consumer<SearchCore.Result> live() { return LIVE.get(); }
    static void setLive(Consumer<SearchCore.Result> consumer) {
        if (consumer == null) LIVE.remove(); else LIVE.set(consumer);
    }

    /**
     * Bounded concurrency view over SHARED_POOL / NESTED_POOL (preserving LIVE, DEPTH+1, REQ_GROUP, and REQ_TASK)
     * without spawning ephemeral OS ThreadPoolExecutors on every search.
     */
    static java.util.concurrent.ExecutorService scopedPool(int workers) {
        final int maxConcurrency = Math.max(1, Math.min(workers, 12));
        final Consumer<SearchCore.Result> scopedLive = LIVE.get();
        final int reqGroup = SearchCore.currentRequestGroup();
        final String reqTask = SearchCore.currentTaskTag();
        final Integer curDepthObj = DEPTH.get();
        final int callerDepth = curDepthObj == null ? 0 : curDepthObj;
        final ThreadPoolExecutor backing = callerDepth == 0 ? SHARED_POOL : NESTED_POOL;
        final java.util.ArrayDeque<Runnable> pending = new java.util.ArrayDeque<>();
        return new java.util.concurrent.AbstractExecutorService() {
            private int active = 0;
            private boolean shutdown = false;
            private boolean stopped = false;
            private final java.util.Set<Thread> runningThreads = new java.util.HashSet<>();
            private final Object lock = new Object();

            private void runScoped(Runnable task, boolean clearInterruptOnExit) {
                Consumer<SearchCore.Result> prevLive = LIVE.get();
                Integer prevDepth = DEPTH.get();
                int prevGroup = SearchCore.currentRequestGroup();
                String prevTask = SearchCore.currentTaskTag();
                Thread cur = Thread.currentThread();
                synchronized (lock) {
                    runningThreads.add(cur);
                    if (stopped) cur.interrupt();
                }
                try {
                    if (scopedLive != null) LIVE.set(scopedLive); else LIVE.remove();
                    DEPTH.set(callerDepth + 1);
                    SearchCore.setRequestScope(reqGroup, reqTask);
                    task.run();
                } finally {
                    synchronized (lock) {
                        runningThreads.remove(cur);
                    }
                    if (clearInterruptOnExit) Thread.interrupted();
                    if (prevLive == null) LIVE.remove(); else LIVE.set(prevLive);
                    if (prevDepth == null) DEPTH.remove(); else DEPTH.set(prevDepth);
                    SearchCore.setRequestScope(prevGroup, prevTask);
                }
            }

            private void scheduleNext() {
                synchronized (lock) {
                    while (!stopped && active < maxConcurrency && !pending.isEmpty()) {
                        final Runnable next = pending.pollFirst();
                        active++;
                        try {
                            backing.execute(() -> {
                                try {
                                    runScoped(next, true);
                                } finally {
                                    synchronized (lock) {
                                        active--;
                                        if (shutdown && active == 0 && pending.isEmpty()) lock.notifyAll();
                                    }
                                    scheduleNext();
                                }
                            });
                        } catch (Throwable submitFailure) {
                            active--;
                            pending.addFirst(next);
                            if (shutdown && active == 0) lock.notifyAll();
                            throw submitFailure;
                        }
                    }
                }
            }

            @Override public void execute(Runnable command) {
                if (command == null) throw new NullPointerException();
                if (callerDepth >= 2) {
                    synchronized (lock) {
                        if (shutdown) throw new java.util.concurrent.RejectedExecutionException("scopedPool已关闭");
                        active++;
                    }
                    try {
                        runScoped(command, false);
                    } finally {
                        synchronized (lock) {
                            active--;
                            if (shutdown && active == 0 && pending.isEmpty()) lock.notifyAll();
                        }
                    }
                    return;
                }
                synchronized (lock) {
                    if (shutdown) throw new java.util.concurrent.RejectedExecutionException("scopedPool已关闭");
                    pending.addLast(command);
                }
                scheduleNext();
            }
            @Override public void shutdown() {
                synchronized (lock) { shutdown = true; if (active == 0 && pending.isEmpty()) lock.notifyAll(); }
                scheduleNext();
            }
            @Override public List<Runnable> shutdownNow() {
                List<Runnable> drained;
                List<Thread> toInterrupt;
                synchronized (lock) {
                    shutdown = true;
                    stopped = true;
                    drained = new ArrayList<>(pending);
                    pending.clear();
                    toInterrupt = new ArrayList<>(runningThreads);
                    if (active == 0) lock.notifyAll();
                }
                for (Thread t : toInterrupt) t.interrupt();
                return drained;
            }
            @Override public boolean isShutdown() { synchronized (lock) { return shutdown; } }
            @Override public boolean isTerminated() { synchronized (lock) { return shutdown && active == 0 && pending.isEmpty(); } }
            @Override public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException {
                long deadline = System.nanoTime() + unit.toNanos(timeout);
                synchronized (lock) {
                    while (!(shutdown && active == 0 && pending.isEmpty())) {
                        long rem = deadline - System.nanoTime();
                        if (rem <= 0L) return false;
                        TimeUnit.NANOSECONDS.timedWait(lock, rem);
                    }
                    return true;
                }
            }
        };
    }

    private ParallelFetch() {}

    interface Work<T> { T run(int index) throws IOException; }

    static final class Attempt<T> {
        final T value;
        final IOException failure;
        private Attempt(T value, IOException failure) { this.value = value; this.failure = failure; }
        static <T> Attempt<T> ok(T value) { return new Attempt<>(value, null); }
        static <T> Attempt<T> failed(IOException failure) { return new Attempt<>(null, failure); }
    }

    static <T> List<Attempt<T>> map(int count, int workers, Work<T> work) throws IOException {
        return map(count, workers, work, null, null);
    }

    static <T> List<Attempt<T>> map(int count, int workers, Work<T> work, Consumer<T> sink) throws IOException {
        return map(count, workers, work, sink, null);
    }

    private static <T> void emitLive(Consumer<T> live, Consumer<SearchCore.Result> scoped, T val) {
        if (val == null) return;
        if (live != null) live.accept(val);
        if (scoped != null) {
            if (val instanceof SearchCore.Result) {
                scoped.accept((SearchCore.Result) val);
            } else if (val instanceof java.util.Collection<?>) {
                for (Object elem : (java.util.Collection<?>) val) {
                    if (elem instanceof SearchCore.Result) scoped.accept((SearchCore.Result) elem);
                }
            }
        }
    }

    /**
     * Runs each item at most once with bounded concurrency using a sliding submission window so
     * callers with many rows never occupy pool threads waiting on per-call permits.
     * Single-item RuntimeExceptions (e.g. one malformed magnet on a detail page) are isolated into
     * Attempt.failed(...) so one bad row never aborts sibling requests.
     */
    static <T> List<Attempt<T>> map(int count, int workers, Work<T> work, Consumer<T> sink, Consumer<T> live) throws IOException {
        if (count <= 0) return Collections.emptyList();
        final Consumer<SearchCore.Result> scoped = LIVE.get();
        final int reqGroup = SearchCore.currentRequestGroup();
        final String reqTask = SearchCore.currentTaskTag();
        Integer curDepthObj = DEPTH.get();
        final int callerDepth = curDepthObj == null ? 0 : curDepthObj;
        if (callerDepth >= 2 || workers <= 1 && count == 1 && callerDepth >= 1) {
            List<Attempt<T>> inline = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("已取消");
                Attempt<T> attempt;
                try {
                    attempt = Attempt.ok(work.run(i));
                } catch (IOException error) {
                    if (SearchCore.isCancellation(error)) {
                        throw new InterruptedIOException("已取消");
                    }
                    attempt = Attempt.failed(error);
                } catch (RuntimeException error) {
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("已取消");
                    attempt = Attempt.failed(new IOException("单条解析失败: " + error.getMessage(), error));
                }
                inline.add(attempt);
                emitLive(live, scoped, attempt.value);
            }
            if (sink != null) {
                for (Attempt<T> attempt : inline) if (attempt.value != null) sink.accept(attempt.value);
            }
            return inline;
        }
        ThreadPoolExecutor pool = callerDepth == 0 ? SHARED_POOL : NESTED_POOL;
        int limit = Math.max(1, Math.min(workers, count));
        CompletionService<Attempt<T>> completion = new ExecutorCompletionService<>(pool);
        Map<Future<Attempt<T>>, Integer> indexes = new HashMap<>(count * 2);
        List<Future<Attempt<T>>> futures = new ArrayList<>(count);
        int nextToSubmit = 0;
        try {
            while (nextToSubmit < limit) {
                submitTask(nextToSubmit++, work, scoped, reqGroup, reqTask, callerDepth, completion, indexes, futures);
            }
            List<Attempt<T>> attempts = new ArrayList<>(Collections.nCopies(count, null));
            for (int completed = 0; completed < count; completed++) {
                Future<Attempt<T>> future;
                try { future = completion.take(); }
                catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new InterruptedIOException("已取消");
                }
                int index = indexes.get(future);
                Attempt<T> attempt;
                try { attempt = future.get(); }
                catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new InterruptedIOException("已取消");
                } catch (ExecutionException e) {
                    Throwable cause = e.getCause();
                    if (cause instanceof IOException) throw (IOException) cause;
                    throw new IOException("并行读取失败", cause);
                }
                if (nextToSubmit < count) {
                    submitTask(nextToSubmit++, work, scoped, reqGroup, reqTask, callerDepth, completion, indexes, futures);
                }
                attempts.set(index, attempt);
                emitLive(live, scoped, attempt.value);
            }
            if (sink != null) for (Attempt<T> attempt : attempts)
                if (attempt.value != null) sink.accept(attempt.value);
            return attempts;
        } finally {
            for (Future<Attempt<T>> f : futures) {
                if (!f.isDone()) f.cancel(true);
            }
        }
    }

    private static <T> void submitTask(
        final int index,
        final Work<T> work,
        final Consumer<SearchCore.Result> scoped,
        final int reqGroup,
        final String reqTask,
        final int callerDepth,
        CompletionService<Attempt<T>> completion,
        Map<Future<Attempt<T>>, Integer> indexes,
        List<Future<Attempt<T>>> futures
    ) {
        Future<Attempt<T>> future = completion.submit(() -> {
            boolean globalPermit = false;
            Consumer<SearchCore.Result> prevLive = LIVE.get();
            Integer prevDepth = DEPTH.get();
            int prevGroup = SearchCore.currentRequestGroup();
            String prevTask = SearchCore.currentTaskTag();
            try {
                if (scoped != null) LIVE.set(scoped); else LIVE.remove();
                DEPTH.set(callerDepth + 1);
                SearchCore.setRequestScope(reqGroup, reqTask);
                if (callerDepth == 0) {
                    globalPermit = DETAILS.tryAcquire(DETAIL_WAIT_MS, TimeUnit.MILLISECONDS);
                    if (!globalPermit) throw new IOException("详情请求并发排队超过 " + DETAIL_WAIT_MS + " ms");
                }
                return Attempt.ok(work.run(index));
            } catch (IOException error) {
                if (SearchCore.isCancellation(error)) throw new InterruptedIOException("已取消");
                return Attempt.failed(error);
            } catch (RuntimeException error) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("已取消");
                return Attempt.failed(new IOException("单条解析失败: " + error.getMessage(), error));
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("已取消");
            } finally {
                if (globalPermit) DETAILS.release();
                if (prevLive == null) LIVE.remove(); else LIVE.set(prevLive);
                if (prevDepth == null) DEPTH.remove(); else DEPTH.set(prevDepth);
                SearchCore.setRequestScope(prevGroup, prevTask);
            }
        });
        indexes.put(future, index);
        futures.add(future);
    }
}
