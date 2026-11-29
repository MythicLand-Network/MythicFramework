package cn.mythicland.framework.bukkit.task;

import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BukkitTaskSchedulerTest {
    @Test
    void detachedWorkStartsWithoutAHeartbeatAndCannotBeSubmittedAfterUnload() throws Exception {
        JavaPlugin plugin = mock(JavaPlugin.class);
        when(plugin.getName()).thenReturn("test");
        BukkitTaskScheduler scheduler = new BukkitTaskScheduler(plugin);
        Thread caller = Thread.currentThread();
        AtomicReference<Thread> worker = new AtomicReference<>();
        CountDownLatch completed = new CountDownLatch(1);
        try {
            scheduler.executeAsyncImmediately(() -> {
                worker.set(Thread.currentThread());
                completed.countDown();
            });
            assertTrue(completed.await(5, TimeUnit.SECONDS));
            assertNotSame(caller, worker.get());
            verify(plugin, never()).getServer();
        } finally {
            scheduler.unload();
        }
        assertThrows(RejectedExecutionException.class, () -> scheduler.executeAsyncImmediately(() -> fail()));
    }
}
