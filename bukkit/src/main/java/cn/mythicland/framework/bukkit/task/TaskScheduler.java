package cn.mythicland.framework.bukkit.task;

public interface TaskScheduler {
    void executeSync(Runnable task);

    void executeSyncIfNeeded(Runnable task);

    ScheduledTaskHandle scheduleSyncRepeating(
            Runnable task,
            long delayTicks,
            long periodTicks
    );

    void executeSyncLater(Runnable task, long delayTicks);

    void executeAsync(Runnable task);

    /** Submits detached work, allowing implementations to bypass scheduler heartbeat delays. */
    default void executeAsyncImmediately(Runnable task) {
        this.executeAsync(task);
    }
}
