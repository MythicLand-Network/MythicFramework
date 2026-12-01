package cn.mythicland.framework.bukkit.task;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Objects;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Runs main-thread work with a shared, cooperative time budget. Individual steps cannot be interrupted.
 */
public final class TickWorkQueue implements Executor, AutoCloseable {
    private final TaskScheduler scheduler;
    private final int maxTasksPerTick;
    private final TickBudget sharedBudget;
    private long budgetNanos;
    private long drainBudgetNanos;
    private long lastDrainTick;
    private final Queue<Runnable> pending = new ArrayDeque<>();
    private final Queue<Runnable> lowPriority = new ArrayDeque<>();
    private final Set<CompletableFuture<?>> completions = new HashSet<>();
    private boolean scheduled;
    private boolean draining;
    private boolean preferLowPriority;
    private volatile boolean closed;
    private boolean executingLowPriority;
    private boolean yielded;
    private Thread executingThread;
    private long startedNanos;

    public TickWorkQueue(
            TaskScheduler scheduler,
            int maxTasksPerTick,
            long budgetNanos
    ) {
        this(scheduler, maxTasksPerTick, budgetNanos, null);
    }

    public TickWorkQueue(
            TaskScheduler scheduler,
            int maxTasksPerTick,
            long budgetNanos,
            TickBudget sharedBudget
    ) {
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
        if (maxTasksPerTick <= 0) throw new IllegalArgumentException("maxTasksPerTick must be positive");
        if (budgetNanos <= 0) throw new IllegalArgumentException("budgetNanos must be positive");
        this.maxTasksPerTick = maxTasksPerTick;
        this.budgetNanos = budgetNanos;
        this.sharedBudget = sharedBudget;
    }

    /**
     * Shared by queues on one thread; reset once per tick before draining any of them.
     */
    public static final class TickBudget {
        private long remainingNanos;
        private long tick;
        private TickWorkQueue deferred;
        private TickWorkQueue preferred;

        public TickBudget(long budgetNanos) {
            this.reset(budgetNanos);
        }

        public void reset(long budgetNanos) {
            if (budgetNanos <= 0L) throw new IllegalArgumentException("budgetNanos must be positive");
            this.tick++;
            this.remainingNanos = budgetNanos;
            this.preferred = this.deferred;
            this.deferred = null;
        }

        private long allowance(TickWorkQueue queue, long requestedNanos) {
            if (this.preferred == queue || this.preferred != null && !this.preferred.hasPendingWork())
                this.preferred = null;
            long available = Math.min(requestedNanos, this.remainingNanos);
            if (this.preferred != null) available = 0L;
            // A queue skipped after an overrun gets a turn before the previous spender next tick.
            if (available <= 0L && this.deferred == null && queue.hasPendingWork()) this.deferred = queue;
            return available;
        }
    }

    public boolean hasPendingWork() {
        synchronized (this.pending) {
            return !this.pending.isEmpty() || !this.lowPriority.isEmpty();
        }
    }

    public <T> CompletableFuture<T> submit(Supplier<T> work) {
        Objects.requireNonNull(work, "work");
        CompletableFuture<T> result = this.newCompletion();
        try {
            this.execute(() -> {
                        if (result.isDone()) return;
                        try {
                            result.complete(work.get());
                        } catch (Exception exception) {
                            result.completeExceptionally(exception);
                        }
                    }
            );
        } catch (RuntimeException exception) {
            result.completeExceptionally(exception);
            throw exception;
        }
        return result;
    }

    @Override
    public void execute(Runnable work) {
        this.enqueue(work, false);
    }

    public void executeLowPriority(Runnable work) {
        this.enqueue(work, true);
    }

    private void enqueue(
            Runnable work,
            boolean low,
            boolean wakingOnMainThread
    ) {
        Objects.requireNonNull(work, "work");
        Queue<Runnable> queue = low ? this.lowPriority : this.pending;
        synchronized (this.pending) {
            if (this.closed) throw new RejectedExecutionException("Tick work queue is closed");
            queue.add(work);
            if (!this.scheduled) {
                this.scheduled = true;
                try {
                    if (wakingOnMainThread && this.sharedBudget != null)
                        this.scheduler.executeSyncLater(this::drainWhenReady, 0L);
                    else this.scheduler.executeSyncLater(this::drain, 1L);
                } catch (RuntimeException rejected) {
                    this.scheduled = false;
                    queue.remove(work);
                    throw rejected;
                }
            }
        }
    }

    public boolean hasBudget() {
        return !this.closed && this.isExecuting() && !this.yielded && this.hasTimeBudget();
    }

    public boolean isExecuting() {
        return Thread.currentThread() == this.executingThread;
    }

    /**
     * Ends the current task's step loop without changing the budget available to other queued work.
     */
    public void yieldBudget() {
        this.yielded = true;
    }

    public void executeIfRunning(Runnable work, boolean lowPriority) {
        if (!this.hasBudget() || lowPriority && !this.executingLowPriority) {
            this.enqueue(work, lowPriority);
            return;
        }
        try {
            work.run();
        } catch (RuntimeException exception) {
            this.enqueue(
                    () -> {
                        throw exception;
                    },
                    lowPriority
            );
        }
    }

    public CompletableFuture<Void> runSteps(BooleanSupplier step) {
        return this.runSteps(step, () -> true, () -> false);
    }

    /**
     * The outcome of one cooperative main-thread step.
     */
    public static final class Step {
        public static final Step CONTINUE = new Step(null);
        public static final Step COMPLETE = new Step(null);
        private final CompletableFuture<?> dependency;

        private Step(CompletableFuture<?> dependency) {
            this.dependency = dependency;
        }

        public static Step await(CompletableFuture<?> dependency) {
            return new Step(Objects.requireNonNull(dependency, "dependency"));
        }
    }

    /**
     * Parks only this operation during an asynchronous wait. On resumption the queue checks
     * eligibility before delivering a dependency failure or running the next step. Cancelling
     * the result releases the wait without cancelling the independently owned dependency.
     */
    public CompletableFuture<Void> runAsyncSteps(
            Supplier<Step> step,
            BooleanSupplier active,
            BooleanSupplier lowPriority
    ) {
        return this.runSteps(step, active, lowPriority, false);
    }

    /**
     * Runs steps until one returns true, yielding between ticks when the budget expires.
     * Eligibility and priority are rechecked for every continuation. Ineligible work completes normally;
     * cancelling the result prevents further steps. Predicates and steps run on the main thread, except
     * that priority is also read on the submitting thread for the initial enqueue.
     */
    public CompletableFuture<Void> runSteps(
            BooleanSupplier step,
            BooleanSupplier active,
            BooleanSupplier lowPriority
    ) {
        Objects.requireNonNull(step, "step");
        return this.runSteps(() -> step.getAsBoolean() ? Step.COMPLETE : Step.CONTINUE, active, lowPriority, false);
    }

    /**
     * Starts inside the current drain when its priority and remaining time budget allow it.
     */
    public CompletableFuture<Void> runStepsIfRunning(
            BooleanSupplier step,
            BooleanSupplier active,
            BooleanSupplier lowPriority
    ) {
        Objects.requireNonNull(step, "step");
        return this.runSteps(() -> step.getAsBoolean() ? Step.COMPLETE : Step.CONTINUE, active, lowPriority, true);
    }

    /**
     * Starts a suspendable operation with the same inline budget and priority checks.
     */
    public CompletableFuture<Void> runStepsIfRunning(
            Supplier<Step> step,
            BooleanSupplier active,
            BooleanSupplier lowPriority
    ) {
        return this.runSteps(step, active, lowPriority, true);
    }

    private CompletableFuture<Void> runSteps(
            Supplier<Step> step,
            BooleanSupplier active,
            BooleanSupplier lowPriority,
            boolean startIfRunning
    ) {
        Objects.requireNonNull(step, "step");
        Objects.requireNonNull(active, "active");
        Objects.requireNonNull(lowPriority, "lowPriority");
        CompletableFuture<Void> completion = this.newCompletion();
        Runnable continuation = new Runnable() {
            private CompletableFuture<?> waiting;

            @Override
            public void run() {
                if (completion.isDone()) return;
                try {
                    if (!active.getAsBoolean()) {
                        completion.complete(null);
                        return;
                    }
                    if (this.waiting != null) {
                        boolean low = lowPriority.getAsBoolean();
                        if (low != TickWorkQueue.this.executingLowPriority) {
                            TickWorkQueue.this.enqueue(this, low);
                            return;
                        }
                        this.waiting.join();
                        this.waiting = null;
                    }
                    do {
                        if (completion.isDone()) return;
                        Step next = step.get();
                        if (next == Step.COMPLETE) {
                            completion.complete(null);
                            return;
                        }
                        if (next.dependency != null) {
                            if (!next.dependency.isDone()) {
                                this.park(next.dependency);
                                return;
                            }
                            next.dependency.join();
                        }
                    } while (TickWorkQueue.this.hasBudget());
                    TickWorkQueue.this.enqueue(this, lowPriority.getAsBoolean());
                } catch (RuntimeException exception) {
                    completion.completeExceptionally(exception);
                }
            }

            private void park(CompletableFuture<?> dependency) {
                this.waiting = dependency;
                boolean low = lowPriority.getAsBoolean();
                Thread mainThread = Thread.currentThread();
                // anyOf detaches the losing listener, including on queue close or cancellation.
                CompletableFuture.anyOf(dependency, completion)
                        .whenComplete((ignored, failure) -> {
                                    if (completion.isDone()) return;
                                    try {
                                        TickWorkQueue.this.enqueue(this, low, Thread.currentThread() == mainThread);
                                    } catch (RuntimeException rejected) {
                                        if (!TickWorkQueue.this.closed) completion.completeExceptionally(rejected);
                                    }
                                }
                        );
            }
        };
        try {
            if (startIfRunning) this.executeIfRunning(continuation, lowPriority.getAsBoolean());
            else this.enqueue(continuation, lowPriority.getAsBoolean());
        } catch (RuntimeException exception) {
            completion.completeExceptionally(exception);
        }
        return completion;
    }

    private void enqueue(Runnable work, boolean lowPriority) {
        this.enqueue(work, lowPriority, false);
    }

    private <T> CompletableFuture<T> newCompletion() {
        CompletableFuture<T> completion = new CompletableFuture<>();
        synchronized (this.pending) {
            if (this.closed) throw new RejectedExecutionException("Tick work queue is closed");
            this.completions.add(completion);
        }
        completion.whenComplete((result, failure) -> {
                    synchronized (this.pending) {
                        this.completions.remove(completion);
                    }
                }
        );
        return completion;
    }

    @Override
    public void close() {
        Set<CompletableFuture<?>> cancelled;
        synchronized (this.pending) {
            this.closed = true;
            this.pending.clear();
            this.lowPriority.clear();
            cancelled = Set.copyOf(this.completions);
        }
        cancelled.forEach(completion -> completion.cancel(false));
    }

    public void setBudgetNanos(long budgetNanos) {
        if (budgetNanos <= 0) throw new IllegalArgumentException("budgetNanos must be positive");
        this.budgetNanos = budgetNanos;
    }

    private void drainWhenReady() {
        if (this.closed) return;
        // A completion may precede the budget reset in the same scheduler heartbeat.
        if (this.lastDrainTick == this.sharedBudget.tick) this.scheduler.executeSyncLater(this::drain, 1L);
        else this.drain();
    }

    private void drain() {
        this.startedNanos = System.nanoTime();
        this.drainBudgetNanos = this.budgetNanos;
        if (this.sharedBudget != null) {
            this.lastDrainTick = this.sharedBudget.tick;
            this.drainBudgetNanos = this.sharedBudget.allowance(this, this.drainBudgetNanos);
        }
        this.draining = true;
        int normalCount;
        int lowCount;
        boolean lowFirst = this.preferLowPriority;
        synchronized (this.pending) {
            normalCount = Math.min(this.maxTasksPerTick, this.pending.size());
            lowCount = Math.min(this.maxTasksPerTick, this.lowPriority.size());
        }
        int firstCount = normalCount;
        int secondCount = lowCount;
        if (lowFirst) {
            firstCount = lowCount;
            secondCount = normalCount;
        }
        int taskCount = firstCount + Math.min(this.maxTasksPerTick - firstCount, secondCount);
        boolean processedLowPriority = false;
        try {
            for (int processed = 0; processed < taskCount && this.drainBudgetNanos > 0L; processed++) {
                Runnable work;
                boolean lowPriority = lowFirst;
                if (processed >= firstCount) lowPriority = !lowPriority;
                synchronized (this.pending) {
                    if (lowPriority) work = this.lowPriority.poll();
                    else work = this.pending.poll();
                }
                if (work == null) break;
                processedLowPriority |= lowPriority;
                this.executingThread = Thread.currentThread();
                this.executingLowPriority = lowPriority;
                this.yielded = false;
                try {
                    work.run();
                } finally {
                    this.executingThread = null;
                    this.executingLowPriority = false;
                }
                if (!this.hasTimeBudget()) break;
            }
        } finally {
            this.draining = false;
            if (this.sharedBudget != null)
                this.sharedBudget.remainingNanos -= System.nanoTime() - this.startedNanos;
            synchronized (this.pending) {
                // A priority that missed its turn starts the next drain without extending the budget.
                this.preferLowPriority = lowCount > 0 && !processedLowPriority && !this.lowPriority.isEmpty();
                if (this.pending.isEmpty() && this.lowPriority.isEmpty()) this.scheduled = false;
                else this.scheduler.executeSyncLater(this::drain, 1L);
            }
        }
    }

    private boolean hasTimeBudget() {
        return this.draining && System.nanoTime() - this.startedNanos < this.drainBudgetNanos;
    }
}
