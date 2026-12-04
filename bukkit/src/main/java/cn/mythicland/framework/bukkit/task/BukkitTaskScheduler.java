package cn.mythicland.framework.bukkit.task;

import cn.mythicland.framework.component.DefaultImplementation;
import cn.mythicland.framework.component.InjectComponent;
import cn.mythicland.framework.component.ManagedLifecycle;
import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

@InjectComponent
@DefaultImplementation
public final class BukkitTaskScheduler implements TaskScheduler, ManagedLifecycle {
    private final JavaPlugin plugin;
    private final ThreadPoolExecutor immediate;

    public BukkitTaskScheduler(JavaPlugin plugin) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        int workers = Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() / 2));
        AtomicInteger sequence = new AtomicInteger();
        this.immediate = new ThreadPoolExecutor(
                workers,
                workers,
                30L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(256),
                task -> {
                    Thread thread = new Thread(task, plugin.getName() + "-worker-" + sequence.incrementAndGet());
                    thread.setDaemon(true);
                    return thread;
                }
        );
        this.immediate.allowCoreThreadTimeOut(true);
    }

    @Override
    public void executeSync(Runnable task) {
        Bukkit.getScheduler().runTask(this.plugin, Objects.requireNonNull(task, "task"));
    }

    @Override
    public void executeSyncIfNeeded(Runnable task) {
        Objects.requireNonNull(task, "task");
        if (Bukkit.isPrimaryThread()) {
            task.run();
            return;
        }
        this.executeSync(task);
    }

    @Override
    public ScheduledTaskHandle scheduleSyncRepeating(
            Runnable task,
            long delayTicks,
            long periodTicks
    ) {
        if (delayTicks < 0L || periodTicks <= 0L) {
            throw new IllegalArgumentException(
                    "Task ticks must be delay >= 0 and period > 0: " + delayTicks + "/" + periodTicks
            );
        }
        return new BukkitScheduledTask(
                Bukkit.getScheduler().runTaskTimer(
                        this.plugin,
                        Objects.requireNonNull(task, "task"),
                        delayTicks,
                        periodTicks
                )
        );
    }

    @Override
    public void executeSyncLater(Runnable task, long delayTicks) {
        if (delayTicks < 0L) throw new IllegalArgumentException("Delay ticks cannot be negative: " + delayTicks);
        Bukkit.getScheduler().runTaskLater(this.plugin, Objects.requireNonNull(task, "task"), delayTicks);
    }

    @Override
    public void executeAsync(Runnable task) {
        Bukkit.getScheduler().runTaskAsynchronously(this.plugin, Objects.requireNonNull(task, "task"));
    }

    @Override
    public void executeAsyncImmediately(Runnable task) {
        this.immediate.execute(Objects.requireNonNull(task, "task"));
    }

    @Override
    public void unload() {
        this.immediate.shutdown();
    }
}
