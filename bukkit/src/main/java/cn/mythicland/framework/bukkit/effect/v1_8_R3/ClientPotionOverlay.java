package cn.mythicland.framework.bukkit.effect.v1_8_R3;

import com.comphenix.protocol.PacketType;
import com.comphenix.protocol.events.PacketEvent;
import net.minecraft.server.v1_8_R3.EntityPlayer;
import net.minecraft.server.v1_8_R3.MobEffect;
import net.minecraft.server.v1_8_R3.MobEffectList;
import net.minecraft.server.v1_8_R3.PacketPlayOutEntityEffect;
import net.minecraft.server.v1_8_R3.PacketPlayOutRemoveEntityEffect;
import org.bukkit.craftbukkit.v1_8_R3.entity.CraftPlayer;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.concurrent.TimeUnit;

/**
 * Projects an effect to one connection and restores the current server effects when cleared.
 * Call show and clear on the server thread. Forward outgoing effect and respawn events from any thread.
 */
public final class ClientPotionOverlay {
    private final CraftPlayer owner;
    private final int entityId;
    private final int effectId;
    private final int[] suppressedEffectIds;
    private final PacketPlayOutEntityEffect effect;
    private final PacketPlayOutRemoveEntityEffect clearEffect;
    private final long refreshIntervalNanos;
    private volatile boolean active;
    private volatile boolean needsReset;
    private long refreshAtNanos;

    public ClientPotionOverlay(
            Player owner,
            PotionEffect effect,
            Collection<PotionEffectType> suppressedEffects
    ) {
        if (effect.getDuration() <= 0) throw new IllegalArgumentException("Overlay duration must be positive");
        this.owner = (CraftPlayer) owner;
        this.entityId = this.owner.getHandle().getId();
        this.effectId = effect.getType().getId();
        var suppressedIds = new LinkedHashSet<Integer>();
        for (var type : suppressedEffects) {
            if (type.getId() != this.effectId) suppressedIds.add(type.getId());
        }
        this.suppressedEffectIds = suppressedIds.stream().mapToInt(Integer::intValue).toArray();
        this.effect = new PacketPlayOutEntityEffect(
                this.entityId,
                new MobEffect(
                        this.effectId, effect.getDuration(), effect.getAmplifier(),
                        effect.isAmbient(), effect.hasParticles()
                )
        );
        this.clearEffect = remove(this.entityId, this.effectId);
        this.refreshIntervalNanos = TimeUnit.MILLISECONDS.toNanos(Math.max(1, effect.getDuration() / 2) * 50L);
    }

    public void show(long nowNanos) {
        var connection = this.owner.getHandle().playerConnection;
        if (!this.active || this.needsReset) {
            this.active = true;
            this.needsReset = false;
            for (int suppressedId : this.suppressedEffectIds)
                connection.sendPacket(remove(this.entityId, suppressedId));
            // Vanilla combines equal effect types and retains an existing stronger effect.
            connection.sendPacket(this.clearEffect);
        } else if (nowNanos - this.refreshAtNanos < 0) {
            return;
        }
        connection.sendPacket(this.effect);
        this.refreshAtNanos = nowNanos + this.refreshIntervalNanos;
    }

    public void clear() {
        if (!this.active) return;
        this.active = false;
        if (!this.owner.isOnline()) return;
        var player = this.owner.getHandle();
        if (player.getId() != this.entityId) return;
        player.playerConnection.sendPacket(this.clearEffect);
        restoreEffect(player, this.effectId);
        for (int suppressedId : this.suppressedEffectIds) restoreEffect(player, suppressedId);
    }

    public void onPacketSending(PacketEvent event) {
        if (!this.active || event.isCancelled() || event.isPlayerTemporary()) return;
        if (event.getPlayer() != this.owner) return;
        var type = event.getPacketType();
        if (type == PacketType.Play.Server.RESPAWN) {
            this.needsReset = true;
            return;
        }
        if (type != PacketType.Play.Server.ENTITY_EFFECT && type != PacketType.Play.Server.REMOVE_ENTITY_EFFECT) return;
        var packet = event.getPacket();
        if (packet.getHandle() == this.effect || packet.getHandle() == this.clearEffect) return;
        if (packet.getIntegers().read(0) != this.entityId) return;
        if (type == PacketType.Play.Server.REMOVE_ENTITY_EFFECT) {
            if (packet.getIntegers().read(1) == this.effectId) event.setCancelled(true);
            return;
        }
        int packetEffectId = Byte.toUnsignedInt(packet.getBytes().read(0));
        if (packetEffectId == this.effectId) {
            event.setCancelled(true);
            return;
        }
        for (int suppressedId : this.suppressedEffectIds) {
            if (packetEffectId != suppressedId) continue;
            event.setCancelled(true);
            return;
        }
    }

    private static PacketPlayOutRemoveEntityEffect remove(int entityId, int effectId) {
        return new PacketPlayOutRemoveEntityEffect(entityId, new MobEffect(effectId, 0));
    }

    private static void restoreEffect(EntityPlayer player, int effectId) {
        var effect = player.getEffect(MobEffectList.byId[effectId]);
        if (effect != null) {
            player.playerConnection.sendPacket(new PacketPlayOutEntityEffect(player.getId(), effect));
        }
    }
}
