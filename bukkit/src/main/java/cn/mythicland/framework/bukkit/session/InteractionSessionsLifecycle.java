package cn.mythicland.framework.bukkit.session;

import cn.mythicland.framework.bukkit.ChatInputSessions;
import cn.mythicland.framework.bukkit.bootstrap.BukkitRegistration;
import cn.mythicland.framework.bukkit.edit.BlockEditSessions;
import cn.mythicland.framework.bukkit.task.ScheduledTaskHandle;
import cn.mythicland.framework.bukkit.task.TaskScheduler;
import cn.mythicland.framework.component.InjectComponent;
import cn.mythicland.framework.component.ManagedLifecycle;
import org.bukkit.plugin.java.JavaPlugin;

@InjectComponent
public final class InteractionSessionsLifecycle implements ManagedLifecycle {
    private final JavaPlugin plugin;
    private final TaskScheduler scheduler;
    private final BlockEditSessions edits;
    private final ChatInputSessions chats;
    private BukkitRegistration registration;

    public InteractionSessionsLifecycle(
            JavaPlugin plugin,
            TaskScheduler scheduler,
            BlockEditSessions edits,
            ChatInputSessions chats
    ) {
        this.plugin = plugin;
        this.scheduler = scheduler;
        this.edits = edits;
        this.chats = chats;
    }

    @Override
    public void load() {
        if (this.registration != null) return;
        BukkitRegistration registration = new BukkitRegistration();
        try {
            registration.registerListener(this.plugin, this.edits);
            registration.registerListener(this.plugin, this.edits.markers());
            registration.registerListener(this.plugin, this.chats);
            registration.addUndoAction(this.edits.markers()::close);
            registration.addUndoAction(this.chats::close);
            registration.addUndoAction(this.edits::close);
            ScheduledTaskHandle task = this.scheduler.scheduleSyncRepeating(this.edits::tick, 1, 1);
            registration.addUndoAction(task::cancel);
            this.registration = registration;
        } catch (RuntimeException | Error failure) {
            try {
                registration.close();
            } catch (RuntimeException | Error cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
            }
            throw failure;
        }
    }

    @Override
    public void reload() {
        this.chats.close();
    }

    @Override
    public void unload() {
        if (this.registration == null) return;
        try {
            this.registration.close();
        } finally {
            this.registration = null;
        }
    }
}
