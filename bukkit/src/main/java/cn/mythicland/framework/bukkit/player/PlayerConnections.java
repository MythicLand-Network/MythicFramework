package cn.mythicland.framework.bukkit.player;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

public final class PlayerConnections {
    private PlayerConnections() {
    }

    /**
     * Tests the captured connection on the main thread, including online players not yet in the lookup.
     */
    public static boolean isCurrent(Player player) {
        if (!player.isOnline()) return false;
        Player registered = Bukkit.getPlayer(player.getUniqueId());
        return registered == null || registered == player;
    }
}
