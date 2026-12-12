package cn.mythicland.framework.bukkit.bootstrap;

import cn.mythicland.framework.bukkit.ChatInputSessions;
import cn.mythicland.framework.bukkit.bossbar.BossBarService;
import cn.mythicland.framework.bukkit.bossbar.BukkitWitherBossBarService;
import cn.mythicland.framework.bukkit.command.CommandRouteCompiler;
import cn.mythicland.framework.bukkit.edit.BlockEditSessions;
import cn.mythicland.framework.bukkit.item.PlayerItemHoldings;
import cn.mythicland.framework.bukkit.menu.MenuManager;
import cn.mythicland.framework.bukkit.message.BukkitActionBarSender;
import cn.mythicland.framework.bukkit.message.BukkitTitleSender;
import cn.mythicland.framework.bukkit.session.InteractionSessionsLifecycle;
import cn.mythicland.framework.bukkit.task.BukkitTaskScheduler;
import cn.mythicland.framework.bukkit.task.ScheduledTaskLifecycle;
import cn.mythicland.framework.bukkit.task.TaskScheduler;
import cn.mythicland.framework.bukkit.visibility.PlayerVisibilityService;
import cn.mythicland.framework.component.ComponentContainer;
import cn.mythicland.framework.component.ComponentResolver;

import java.util.Set;

import org.bukkit.plugin.java.JavaPlugin;

public final class BukkitComponents {
    public enum Capability {COMMANDS, MENUS, SCHEDULED_TASKS, PLAYER_DISPLAY, INTERACTION_SESSIONS, ITEM_HOLDINGS}

    private BukkitComponents() {
    }

    public static ComponentContainer create(JavaPlugin plugin, Capability... capabilities) {
        Set<Capability> requested = Set.of(capabilities);
        ComponentContainer components = new ComponentContainer();
        components.bind(plugin);
        components.bind(JavaPlugin.class, plugin);
        components.bind(ComponentContainer.class, components);
        components.bind(ComponentResolver.class, components);
        if (requested.contains(Capability.COMMANDS)) components.bind(new CommandRouteCompiler(components));
        boolean menus = requested.contains(Capability.MENUS) || requested.contains(Capability.ITEM_HOLDINGS);
        if (menus || requested.contains(Capability.SCHEDULED_TASKS)
                || requested.contains(Capability.INTERACTION_SESSIONS)) {
            TaskScheduler scheduler = new BukkitTaskScheduler(plugin);
            components.bind(TaskScheduler.class, scheduler);
            if (menus) components.bind(new MenuManager(plugin, components, scheduler));
            if (requested.contains(Capability.SCHEDULED_TASKS)) {
                components.bind(new ScheduledTaskLifecycle(components, scheduler));
            }
            if (requested.contains(Capability.INTERACTION_SESSIONS)) {
                BlockEditSessions edits = new BlockEditSessions();
                ChatInputSessions chats = new ChatInputSessions(scheduler);
                components.bind(edits);
                components.bind(chats);
                components.bind(new InteractionSessionsLifecycle(plugin, scheduler, edits, chats));
            }
        }
        if (requested.contains(Capability.ITEM_HOLDINGS)) {
            components.bind(new PlayerItemHoldings(components.resolve(MenuManager.class)));
        }
        if (requested.contains(Capability.PLAYER_DISPLAY)) {
            components.bind(BossBarService.class, new BukkitWitherBossBarService(plugin));
            components.bind(new BukkitActionBarSender());
            components.bind(new BukkitTitleSender());
            components.bind(new PlayerVisibilityService());
        }
        return components;
    }
}
