package cn.mythicland.framework.bukkit.effect.v1_8_R3;

import com.comphenix.protocol.PacketType;
import com.comphenix.protocol.events.PacketContainer;
import net.minecraft.server.v1_8_R3.MobEffectList;
import net.minecraft.server.v1_8_R3.PacketPlayOutAnimation;
import org.bukkit.craftbukkit.v1_8_R3.entity.CraftPlayer;
import org.bukkit.entity.Player;

/**
 * A server-thread-owned swing stream whose outgoing packets can be recognized on network threads.
 */
public final class PlayerSwingView {
    private final CraftPlayer owner;
    private final int entityId;
    private final PacketPlayOutAnimation animation;

    public PlayerSwingView(Player owner) {
        this.owner = (CraftPlayer) owner;
        var player = this.owner.getHandle();
        this.entityId = player.getId();
        this.animation = new PacketPlayOutAnimation(player, 0);
    }

    public int entityId() {
        return this.entityId;
    }

    public boolean matches(Player owner, int entityId) {
        return this.owner == owner && this.entityId == entityId;
    }

    public void send(boolean includeViewers, boolean includeOwner) {
        var player = this.owner.getHandle();
        if (!includeViewers) {
            if (includeOwner) player.playerConnection.sendPacket(this.animation);
            return;
        }
        var tracker = player.u().getTracker();
        if (includeOwner) tracker.sendPacketToEntity(player, this.animation);
        else tracker.a(player, this.animation);
    }

    /**
     * Suppresses duplicate native broadcasts while keeping the owner's incoming swing untouched.
     */
    public boolean suppresses(PacketContainer packet, Player recipient) {
        if (packet.getType() != PacketType.Play.Server.ANIMATION) return false;
        if (packet.getHandle() == this.animation) return false;
        var fields = packet.getIntegers();
        return fields.read(0) == this.entityId
                && fields.read(1) == 0
                && recipient.getEntityId() != this.entityId;
    }

    public static int durationTicks(Player owner) {
        var player = ((CraftPlayer) owner).getHandle();
        var haste = player.getEffect(MobEffectList.FASTER_DIG);
        if (haste != null) return Math.max(1, 5 - haste.getAmplifier());
        var fatigue = player.getEffect(MobEffectList.SLOWER_DIG);
        if (fatigue != null) return 6 + 2 * (1 + fatigue.getAmplifier());
        return 6;
    }
}
