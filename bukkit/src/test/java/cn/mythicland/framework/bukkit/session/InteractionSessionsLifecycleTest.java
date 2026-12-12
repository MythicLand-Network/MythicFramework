package cn.mythicland.framework.bukkit.session;

import cn.mythicland.framework.bukkit.ChatInputSessions;
import cn.mythicland.framework.bukkit.edit.BlockEditSessions;
import cn.mythicland.framework.bukkit.edit.TemporaryItemMarkers;
import cn.mythicland.framework.bukkit.task.ScheduledTaskHandle;
import cn.mythicland.framework.bukkit.task.TaskScheduler;
import org.bukkit.Bukkit;
import org.bukkit.event.HandlerList;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

final class InteractionSessionsLifecycleTest {
    @Test
    void closesSessionsAndRegistrationsAfterSchedulingFails() {
        JavaPlugin plugin = mock(JavaPlugin.class);
        PluginManager plugins = mock(PluginManager.class);
        TaskScheduler scheduler = mock(TaskScheduler.class);
        BlockEditSessions edits = mock(BlockEditSessions.class);
        TemporaryItemMarkers markers = mock(TemporaryItemMarkers.class);
        ChatInputSessions chats = mock(ChatInputSessions.class);
        when(edits.markers()).thenReturn(markers);
        IllegalStateException failure = new IllegalStateException("scheduler stopped");
        when(scheduler.scheduleSyncRepeating(any(Runnable.class), eq(1L), eq(1L))).thenThrow(failure);
        InteractionSessionsLifecycle lifecycle = new InteractionSessionsLifecycle(plugin, scheduler, edits, chats);

        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class);
             MockedStatic<HandlerList> handlers = mockStatic(HandlerList.class)) {
            bukkit.when(Bukkit::getPluginManager).thenReturn(plugins);

            assertSame(failure, assertThrows(IllegalStateException.class, lifecycle::load));
            lifecycle.unload();

            verify(edits).close();
            verify(chats).close();
            verify(markers).close();
            handlers.verify(() -> HandlerList.unregisterAll(edits));
            handlers.verify(() -> HandlerList.unregisterAll(markers));
            handlers.verify(() -> HandlerList.unregisterAll(chats));
        }
    }

    @Test
    void reloadClearsChatAndUnloadReleasesEachResourceOnce() {
        JavaPlugin plugin = mock(JavaPlugin.class);
        PluginManager plugins = mock(PluginManager.class);
        TaskScheduler scheduler = mock(TaskScheduler.class);
        ScheduledTaskHandle task = mock(ScheduledTaskHandle.class);
        BlockEditSessions edits = mock(BlockEditSessions.class);
        TemporaryItemMarkers markers = mock(TemporaryItemMarkers.class);
        ChatInputSessions chats = mock(ChatInputSessions.class);
        when(edits.markers()).thenReturn(markers);
        when(scheduler.scheduleSyncRepeating(any(Runnable.class), eq(1L), eq(1L))).thenReturn(task);
        InteractionSessionsLifecycle lifecycle = new InteractionSessionsLifecycle(plugin, scheduler, edits, chats);

        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class);
             MockedStatic<HandlerList> handlers = mockStatic(HandlerList.class)) {
            bukkit.when(Bukkit::getPluginManager).thenReturn(plugins);

            lifecycle.load();
            lifecycle.load();
            lifecycle.reload();
            lifecycle.unload();
            lifecycle.unload();

            verify(plugins).registerEvents(edits, plugin);
            verify(plugins).registerEvents(markers, plugin);
            verify(plugins).registerEvents(chats, plugin);
            verify(task).cancel();
            verify(edits).close();
            verify(chats, times(2)).close();
            verify(markers).close();
            handlers.verify(() -> HandlerList.unregisterAll(edits));
            handlers.verify(() -> HandlerList.unregisterAll(markers));
            handlers.verify(() -> HandlerList.unregisterAll(chats));
        }
    }
}
