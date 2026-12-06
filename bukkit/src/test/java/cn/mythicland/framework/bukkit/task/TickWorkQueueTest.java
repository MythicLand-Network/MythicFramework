package cn.mythicland.framework.bukkit.task;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

final class TickWorkQueueTest {
    private final List<Runnable> ticks = new ArrayList<>();

    @Test
    void startsPreparedStepsWithinTheCurrentDrainWithoutAnotherTick() {
        TickWorkQueue queue = this.queue(1, TimeUnit.SECONDS.toNanos(10));
        List<Integer> completed = new ArrayList<>();
        queue.execute(() -> {
                    var preparation = queue.runStepsIfRunning(
                            () -> {
                                completed.add(completed.size());
                                return completed.size() == 3;
                            },
                            () -> true,
                            () -> false
                    );
                    assertTrue(preparation.isDone());
                }
        );
        this.tick();
        assertEquals(List.of(0, 1, 2), completed);
        assertTrue(this.ticks.isEmpty());
    }

    @Test
    void preparedStepsStillWaitAfterTheCurrentDrainYieldsItsBudget() {
        TickWorkQueue queue = this.queue(1, TimeUnit.SECONDS.toNanos(10));
        List<Integer> completed = new ArrayList<>();
        queue.execute(() -> {
                    queue.yieldBudget();
                    var preparation = queue.runStepsIfRunning(
                            () -> {
                                completed.add(1);
                                return true;
                            },
                            () -> true,
                            () -> false
                    );
                    assertFalse(preparation.isDone());
                }
        );
        this.tick();
        assertTrue(completed.isEmpty());
        this.tick();
        assertEquals(List.of(1), completed);
    }

    @Test
    void defersWorkAndPreservesOrderAcrossTicks() {
        TickWorkQueue queue = this.queue(2, TimeUnit.SECONDS.toNanos(10));
        List<Integer> completed = new ArrayList<>();
        List<CompletableFuture<Integer>> results = new ArrayList<>();
        for (int index = 0; index < 5; index++) {
            int value = index;
            results.add(queue.submit(() -> {
                                completed.add(value);
                                return value;
                            }
                    )
            );
        }
        assertEquals(1, this.ticks.size());
        assertTrue(completed.isEmpty());
        this.tick();
        assertEquals(List.of(0, 1), completed);
        assertFalse(results.get(2).isDone());
        this.tick();
        assertEquals(List.of(0, 1, 2, 3), completed);
        this.tick();
        assertEquals(List.of(0, 1, 2, 3, 4), completed);
        assertTrue(this.ticks.isEmpty());
        for (int index = 0; index < results.size(); index++) assertEquals(index, results.get(index).join());
    }

    @Test
    void keepsNestedSubmissionsForTheNextTickAndContinuesAfterFailure() {
        TickWorkQueue queue = this.queue(4, TimeUnit.SECONDS.toNanos(10));
        List<CompletableFuture<Integer>> nested = new ArrayList<>();
        CompletableFuture<Integer> failed = queue.submit(() -> {
                    nested.add(queue.submit(() -> 7));
                    throw new IllegalStateException("invalid payload");
                }
        );
        CompletableFuture<Integer> next = queue.submit(() -> 3);
        this.tick();
        assertTrue(failed.isCompletedExceptionally());
        assertEquals(3, next.join());
        assertFalse(nested.getFirst().isDone());
        this.tick();
        assertEquals(7, nested.getFirst().join());
        assertTrue(this.ticks.isEmpty());
        CompletableFuture<Integer> later = queue.submit(() -> 9);
        this.tick();
        assertEquals(9, later.join());
    }

    @Test
    void sharesTheDrainBudgetWithWorkAndClearsItAfterFailure() {
        TickWorkQueue queue = this.queue(4, TimeUnit.SECONDS.toNanos(10));
        assertFalse(queue.hasBudget());
        queue.execute(() -> {
                    assertTrue(queue.hasBudget());
                    throw new IllegalStateException("invalid initialization");
                }
        );
        CompletableFuture<Boolean> next = queue.submit(queue::hasBudget);

        assertThrows(IllegalStateException.class, this::tick);
        assertFalse(queue.hasBudget());
        assertFalse(next.isDone());
        this.tick();
        assertTrue(next.join());
        assertFalse(queue.hasBudget());
    }

    @Test
    void yieldsWhenTheTimeBudgetIsExhausted() {
        TickWorkQueue queue = this.queue(4, 1L);
        CompletableFuture<Integer> first = queue.submit(() -> {
                    assertFalse(queue.hasBudget());
                    return 1;
                }
        );
        CompletableFuture<Integer> second = queue.submit(() -> 2);
        this.tick();
        assertEquals(1, first.join());
        assertFalse(second.isDone());
        this.tick();
        assertEquals(2, second.join());
    }

    @Test
    void executorSharesTheBudgetAndReschedulesAfterAnUncaughtFailure() {
        TickWorkQueue queue = this.queue(1, TimeUnit.SECONDS.toNanos(10));
        List<Integer> completed = new ArrayList<>();
        queue.execute(() -> completed.add(1));
        queue.execute(() -> {
                    throw new IllegalStateException("invalid initialization");
                }
        );
        CompletableFuture<Integer> last = queue.submit(() -> 3);
        this.tick();
        assertEquals(List.of(1), completed);
        assertFalse(last.isDone());
        assertThrows(IllegalStateException.class, this::tick);
        assertFalse(last.isDone());
        this.tick();
        assertEquals(3, last.join());
        assertTrue(this.ticks.isEmpty());
    }

    @Test
    void runsNormalWorkBeforeLowPriorityWorkAndDefersNestedSubmissions() {
        TickWorkQueue queue = this.queue(4, TimeUnit.SECONDS.toNanos(10));
        List<Integer> completed = new ArrayList<>();
        queue.executeLowPriority(() -> completed.add(3));
        queue.execute(() -> {
                    completed.add(1);
                    queue.execute(() -> completed.add(4));
                }
        );
        queue.execute(() -> completed.add(2));
        this.tick();
        assertEquals(List.of(1, 2, 3), completed);
        this.tick();
        assertEquals(List.of(1, 2, 3, 4), completed);
    }

    @Test
    void sharesTheTimeBudgetBetweenPriorities() {
        TickWorkQueue queue = this.queue(4, 1L);
        List<Integer> completed = new ArrayList<>();
        queue.executeLowPriority(() -> completed.add(2));
        queue.execute(() -> completed.add(1));
        this.tick();
        assertEquals(List.of(1), completed);
        this.tick();
        assertEquals(List.of(1, 2), completed);
        assertTrue(this.ticks.isEmpty());
    }

    @Test
    void appliesTheChangedBudgetToTheNextDrain() {
        TickWorkQueue queue = this.queue(4, 1L);
        List<Integer> completed = new ArrayList<>();
        queue.execute(() -> completed.add(1));
        queue.execute(() -> completed.add(2));
        queue.executeLowPriority(() -> completed.add(3));
        this.tick();
        assertEquals(List.of(1), completed);
        queue.setBudgetNanos(TimeUnit.SECONDS.toNanos(10));
        this.tick();
        assertEquals(List.of(1, 3, 2), completed);
        assertThrows(IllegalArgumentException.class, () -> queue.setBudgetNanos(0));
    }

    @Test
    void bothPrioritiesProgressWhenNormalWorkAlwaysExhaustsTheTimeBudget() {
        TickWorkQueue queue = this.queue(4, 1L);
        AtomicInteger normalSteps = new AtomicInteger();
        CompletableFuture<Void> normal = queue.runSteps(() -> {
                    normalSteps.incrementAndGet();
                    return false;
                }
        );
        List<Integer> restored = new ArrayList<>();
        queue.executeLowPriority(() -> restored.add(1));
        queue.executeLowPriority(() -> restored.add(2));

        this.tick();
        assertTrue(restored.isEmpty());
        this.tick();
        assertEquals(List.of(1), restored);
        this.tick();
        this.tick();
        assertEquals(List.of(1, 2), restored);
        assertEquals(2, normalSteps.get());
        assertFalse(normal.isDone());
        normal.cancel(false);
        this.tick();
        assertTrue(this.ticks.isEmpty());
    }

    @Test
    void bothPrioritiesProgressWhenNormalWorkAlwaysUsesTheTaskLimit() {
        TickWorkQueue queue = this.queue(1, TimeUnit.SECONDS.toNanos(10));
        AtomicInteger normalSteps = new AtomicInteger();
        CompletableFuture<Void> normal = queue.runSteps(() -> {
                    normalSteps.incrementAndGet();
                    queue.yieldBudget();
                    return false;
                }
        );
        CompletableFuture<Integer> restored = new CompletableFuture<>();
        queue.executeLowPriority(() -> restored.complete(normalSteps.get()));

        this.tick();
        assertFalse(restored.isDone());
        this.tick();
        assertEquals(1, restored.join());
        this.tick();
        assertEquals(2, normalSteps.get());
        normal.cancel(false);
        this.tick();
        assertTrue(this.ticks.isEmpty());
    }

    private TickWorkQueue queue(int maxTasks, long budgetNanos) {
        return this.queue(maxTasks, budgetNanos, null);
    }

    private TickWorkQueue queue(
            int maxTasks,
            long budgetNanos,
            TickWorkQueue.TickBudget sharedBudget
    ) {
        TaskScheduler scheduler = mock(TaskScheduler.class);
        doAnswer(call -> {
                    this.ticks.add(call.getArgument(0));
                    return null;
                }
        )
                .when(scheduler)
                .executeSyncLater(any(), eq(1L));
        return new TickWorkQueue(scheduler, maxTasks, budgetNanos, sharedBudget);
    }

    @Test
    void sharedBudgetDefersOverrunsWithoutStarvingAnotherQueue() {
        long allowance = TimeUnit.MILLISECONDS.toNanos(1);
        var budget = new TickWorkQueue.TickBudget(allowance);
        var login = this.queue(4, allowance, budget);
        var menu = this.queue(4, allowance, budget);
        var loading = login.runSteps(() -> {
                    long started = System.nanoTime();
                    while (System.nanoTime() - started < allowance) Thread.onSpinWait();
                    return false;
                }
        );
        var opened = menu.submit(() -> true);

        this.tick();
        this.tick();
        assertFalse(opened.isDone(), "Queues must not each spend the shared allowance");
        assertTrue(menu.hasPendingWork());

        budget.reset(allowance);
        this.tick();
        assertFalse(opened.isDone());
        this.tick();
        assertTrue(opened.join());
        assertFalse(menu.hasPendingWork());
        loading.cancel(false);
    }

    @Test
    void stepsYieldWithoutConsumingTheNextTasksBudget() {
        TickWorkQueue queue = this.queue(4, TimeUnit.SECONDS.toNanos(10));
        AtomicInteger steps = new AtomicInteger();
        CompletableFuture<Void> completion = queue.runSteps(() -> {
                    queue.yieldBudget();
                    return steps.incrementAndGet() == 2;
                }
        );
        CompletableFuture<Boolean> following = queue.submit(queue::hasBudget);

        this.tick();
        assertEquals(1, steps.get());
        assertFalse(completion.isDone());
        assertTrue(following.join());
        this.tick();
        assertEquals(2, steps.get());
        assertTrue(completion.isDone());
    }

    @Test
    void stopsStaleOrCancelledStepsAndPropagatesStepFailures() {
        TickWorkQueue queue = this.queue(4, TimeUnit.SECONDS.toNanos(10));
        AtomicBoolean active = new AtomicBoolean(true);
        AtomicInteger steps = new AtomicInteger();
        CompletableFuture<Void> stale = queue.runSteps(
                () -> {
                    steps.incrementAndGet();
                    queue.yieldBudget();
                    return false;
                },
                active::get,
                () -> false
        );
        this.tick();
        active.set(false);
        this.tick();
        assertEquals(1, steps.get());
        assertTrue(stale.isDone());

        CompletableFuture<Void> cancelled = queue.runSteps(() -> {
                    steps.incrementAndGet();
                    return true;
                }
        );
        cancelled.cancel(false);
        CompletableFuture<Void> failed = queue.runSteps(() -> {
                    throw new IllegalStateException("Invalid step");
                }
        );
        this.tick();
        assertEquals(1, steps.get());
        assertTrue(failed.isCompletedExceptionally());
    }

    @Test
    void rechecksPriorityAndKeepsLowPriorityInlineWorkBehindNormalTasks() {
        TickWorkQueue queue = this.queue(4, TimeUnit.SECONDS.toNanos(10));
        AtomicBoolean lowPriority = new AtomicBoolean();
        List<String> completed = new ArrayList<>();
        queue.runSteps(
                () -> {
                    completed.add("step");
                    lowPriority.set(true);
                    queue.yieldBudget();
                    return completed.size() > 1;
                },
                () -> true,
                lowPriority::get
        );
        this.tick();
        queue.execute(() -> {
                    completed.add("normal");
                    queue.executeIfRunning(() -> completed.add("inline"), false);
                    queue.executeIfRunning(() -> completed.add("low"), true);
                }
        );
        this.tick();
        assertEquals(List.of("step", "normal", "inline", "step"), completed);
        this.tick();
        assertEquals("low", completed.getLast());
    }

    @Test
    void closeCancelsResultsAndDiscardsScheduledWork() {
        TickWorkQueue queue = this.queue(4, TimeUnit.SECONDS.toNanos(10));
        AtomicInteger steps = new AtomicInteger();
        CompletableFuture<Void> result = queue.runSteps(() -> steps.incrementAndGet() == 2);
        CompletableFuture<Integer> submitted = queue.submit(steps::incrementAndGet);
        queue.close();
        queue.close();
        this.tick();
        assertEquals(0, steps.get());
        assertTrue(result.isCancelled());
        assertTrue(submitted.isCancelled());
        assertTrue(this.ticks.isEmpty());
        assertThrows(
                RejectedExecutionException.class,
                () -> queue.execute(() -> {
                        }
                )
        );
    }

    @Test
    void closingFromQueuedWorkAlsoRejectsInlineContinuations() {
        TickWorkQueue queue = this.queue(4, TimeUnit.SECONDS.toNanos(10));
        queue.execute(() -> {
                    queue.close();
                    assertFalse(queue.hasBudget());
                    assertThrows(
                            RejectedExecutionException.class,
                            () -> queue.executeIfRunning(
                                    () -> fail("Closed work must not continue inline"), false
                            )
                    );
                }
        );
        this.tick();
        assertTrue(this.ticks.isEmpty());
    }

    @Test
    void parkedWorkReleasesTheQueueAndResumesWithinTheMainThreadBudget() {
        TickWorkQueue queue = this.queue(4, TimeUnit.SECONDS.toNanos(10));
        Thread main = Thread.currentThread();
        var worker = new CompletableFuture<Void>();
        AtomicInteger steps = new AtomicInteger();
        var result = queue.runAsyncSteps(
                () -> {
                    assertSame(main, Thread.currentThread());
                    assertTrue(queue.hasBudget());
                    if (steps.incrementAndGet() == 1) return TickWorkQueue.Step.await(worker);
                    return TickWorkQueue.Step.COMPLETE;
                },
                () -> true,
                () -> false
        );
        var other = queue.submit(queue::hasBudget);
        this.tick();
        assertTrue(other.join());
        assertTrue(this.ticks.isEmpty());
        assertFalse(queue.hasPendingWork());

        CompletableFuture.runAsync(() -> worker.complete(null)).join();
        assertFalse(result.isDone());
        assertEquals(1, this.ticks.size());
        this.tick();
        result.join();
        assertEquals(2, steps.get());
        assertTrue(this.ticks.isEmpty());
    }

    @Test
    void cancellationAndCloseDetachFromSharedWorkAndNeverWakeTheQueue() {
        TickWorkQueue queue = this.queue(4, TimeUnit.SECONDS.toNanos(10));
        var worker = new CompletableFuture<Void>();
        var first = queue.runAsyncSteps(() -> TickWorkQueue.Step.await(worker), () -> true, () -> false);
        var second = queue.runAsyncSteps(() -> TickWorkQueue.Step.await(worker), () -> true, () -> false);
        this.tick();
        first.cancel(false);
        assertFalse(second.isDone());
        queue.close();
        assertTrue(second.isCancelled());
        assertEquals(0, worker.getNumberOfDependents());
        assertTrue(worker.complete(null));
        assertTrue(this.ticks.isEmpty());
    }

    @Test
    void dependencyFailureReturnsToTheQueueAndSkipsStaleConsumers() {
        TickWorkQueue queue = this.queue(4, TimeUnit.SECONDS.toNanos(10));
        var worker = new CompletableFuture<Void>();
        var active = new AtomicBoolean(true);
        var stale = queue.runAsyncSteps(() -> TickWorkQueue.Step.await(worker), active::get, () -> false);
        var current = queue.runAsyncSteps(() -> TickWorkQueue.Step.await(worker), () -> true, () -> false);
        this.tick();
        active.set(false);
        var failure = new IllegalArgumentException("decode failed");
        CompletableFuture.runAsync(() -> worker.completeExceptionally(failure)).join();
        assertFalse(current.isDone());
        this.tick();
        stale.join();
        assertSame(failure, assertThrows(java.util.concurrent.CompletionException.class, current::join).getCause());
    }

    @Test
    void readyDependencyCanUseThisHeartbeatButCannotOpenASecondDrainInIt() {
        long allowance = TimeUnit.SECONDS.toNanos(2);
        var budget = new TickWorkQueue.TickBudget(allowance);
        TaskScheduler scheduler = mock(TaskScheduler.class);
        var ready = new ArrayList<Runnable>();
        doAnswer(call -> this.ticks.add(call.getArgument(0))).when(scheduler).executeSyncLater(any(), eq(1L));
        doAnswer(call -> ready.add(call.getArgument(0))).when(scheduler).executeSyncLater(any(), eq(0L));
        var queue = new TickWorkQueue(scheduler, 1, allowance, budget);
        var first = new CompletableFuture<Void>();
        var second = new CompletableFuture<Void>();
        var steps = new AtomicInteger();
        var result = queue.runAsyncSteps(
                () -> switch (steps.getAndIncrement()) {
                    case 0 -> TickWorkQueue.Step.await(first);
                    case 1 -> TickWorkQueue.Step.await(second);
                    default -> TickWorkQueue.Step.COMPLETE;
                },
                () -> true,
                () -> false
        );
        this.tick();
        first.complete(null);
        assertEquals(1, ready.size());
        // The transaction callback may precede the repeating budget reset in this heartbeat.
        budget.reset(allowance);
        ready.removeFirst().run();
        assertEquals(2, steps.get());
        second.complete(null);
        ready.removeFirst().run();
        assertFalse(result.isDone());
        assertEquals(1, this.ticks.size());
        budget.reset(allowance);
        this.tick();
        result.join();
        assertEquals(3, steps.get());
    }

    @Test
    void workerCompletionSchedulesOneNormalDrainEvenBetweenHeartbeats() {
        long allowance = TimeUnit.SECONDS.toNanos(2);
        var budget = new TickWorkQueue.TickBudget(allowance);
        var queue = this.queue(1, allowance, budget);
        var dependency = new CompletableFuture<Void>();
        var steps = new AtomicInteger();
        var result = queue.runAsyncSteps(
                () -> steps.getAndIncrement() == 0
                        ? TickWorkQueue.Step.await(dependency) : TickWorkQueue.Step.COMPLETE,
                () -> true,
                () -> false
        );
        this.tick();
        CompletableFuture.runAsync(() -> dependency.complete(null)).join();
        assertEquals(1, this.ticks.size());
        budget.reset(allowance);
        this.tick();
        result.join();
        assertTrue(this.ticks.isEmpty());
    }

    @Test
    void inlineAsyncStepsConsumeTheEnclosingQueueBudgetAndCanPark() {
        var queue = this.queue(1, TimeUnit.SECONDS.toNanos(2));
        var dependency = new CompletableFuture<Void>();
        var steps = new AtomicInteger();
        queue.execute(() -> {
                    var result = queue.runStepsIfRunning(
                            () -> steps.getAndIncrement() == 0
                                    ? TickWorkQueue.Step.await(dependency) : TickWorkQueue.Step.COMPLETE,
                            () -> true,
                            () -> false
                    );
                    assertEquals(1, steps.get());
                    assertFalse(result.isDone());
                }
        );
        this.tick();
        assertTrue(this.ticks.isEmpty());
        dependency.complete(null);
        this.tick();
        assertEquals(2, steps.get());
    }

    private void tick() {
        this.ticks.removeFirst().run();
    }
}
