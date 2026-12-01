package cn.mythicland.framework.bukkit.task;

import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.Test;

import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BukkitTaskSchedulerTest {
    @Test
    void detachedWorkStartsWithoutAHeartbeatAndCannotBeSubmittedAfterUnload() throws Exception {
        JavaPlugin plugin = mock(JavaPlugin.class);
        when(plugin.getName()).thenReturn("test");
        BukkitTaskScheduler scheduler = new BukkitTaskScheduler(plugin);
        Thread caller = Thread.currentThread();
        try {
            var worker = scheduler.supplyAsyncImmediately(Thread::currentThread);
            assertNotSame(caller, worker.get(5, TimeUnit.SECONDS));
            verify(plugin, never()).getServer();
        } finally {
            scheduler.unload();
        }
        assertThrows(RejectedExecutionException.class, () -> scheduler.supplyAsyncImmediately(() -> fail()));
    }
}
