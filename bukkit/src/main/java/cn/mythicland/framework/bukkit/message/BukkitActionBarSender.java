package cn.mythicland.framework.bukkit.message;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

public final class BukkitActionBarSender {
    private static final byte ACTION_BAR_POSITION = 2;

    // Reflection lookups are resolved once; resolving them per call showed up in server tick samples.
    private volatile Access access;

    public void send(Player player, String message) {
        if (player == null || message == null || message.isBlank()) return;
        try {
            Access resolved = this.access();
            Object connection = resolved.connection().get(resolved.getHandle().invoke(player));
            Object component = resolved.serialize().invoke(
                    null,
                    "{\"text\":\"" + this.escapeJson(ChatColor.translateAlternateColorCodes('&', message)) + "\"}"
            );
            Object packet = resolved.packetConstructor().newInstance(component, ACTION_BAR_POSITION);
            resolved.sendPacket().invoke(connection, packet);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
    }

    private Access access() throws ReflectiveOperationException {
        Access resolved = this.access;
        if (resolved != null) return resolved;
        String version = this.detectVersion();
        Class<?> craftPlayerClass = Class.forName("org.bukkit.craftbukkit." + version + ".entity.CraftPlayer");
        Class<?> packetClass = Class.forName("net.minecraft.server." + version + ".Packet");
        Class<?> entityPlayerClass = Class.forName("net.minecraft.server." + version + ".EntityPlayer");
        Class<?> playerConnectionClass = Class.forName("net.minecraft.server." + version + ".PlayerConnection");
        Class<?> chatComponentType = Class.forName("net.minecraft.server." + version + ".IChatBaseComponent");
        Class<?> chatSerializerClass = Class.forName(
                "net.minecraft.server." + version + ".IChatBaseComponent$ChatSerializer"
        );
        Class<?> packetType = Class.forName("net.minecraft.server." + version + ".PacketPlayOutChat");
        resolved = new Access(
                craftPlayerClass.getMethod("getHandle"),
                entityPlayerClass.getField("playerConnection"),
                playerConnectionClass.getMethod("sendPacket", packetClass),
                chatSerializerClass.getMethod("a", String.class),
                packetType.getConstructor(chatComponentType, byte.class)
        );
        this.access = resolved;
        return resolved;
    }

    private record Access(
            Method getHandle,
            Field connection,
            Method sendPacket,
            Method serialize,
            Constructor<?> packetConstructor
    ) {
    }

    private String detectVersion() {
        String packageName = Bukkit.getServer().getClass().getPackage().getName();
        return packageName.substring(packageName.lastIndexOf('.') + 1);
    }

    private String escapeJson(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
