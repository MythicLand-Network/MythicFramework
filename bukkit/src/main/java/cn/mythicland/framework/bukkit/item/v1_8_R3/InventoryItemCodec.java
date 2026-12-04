package cn.mythicland.framework.bukkit.item.v1_8_R3;

import net.minecraft.server.v1_8_R3.Item;
import net.minecraft.server.v1_8_R3.NBTCompressedStreamTools;
import net.minecraft.server.v1_8_R3.NBTTagCompound;
import net.minecraft.server.v1_8_R3.NBTBase;
import net.minecraft.server.v1_8_R3.NBTTagByteArray;
import net.minecraft.server.v1_8_R3.NBTTagIntArray;
import net.minecraft.server.v1_8_R3.NBTTagList;
import net.minecraft.server.v1_8_R3.NBTTagString;
import org.bukkit.Material;
import org.bukkit.craftbukkit.v1_8_R3.inventory.CraftItemStack;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.io.BukkitObjectInputStream;

import java.io.*;
import java.util.Base64;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.zip.Deflater;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

public final class InventoryItemCodec {
    private static final int MAGIC = 0x50495449;
    private static final int VERSION = 1;

    private InventoryItemCodec() {
    }

    public static ItemStack copy(ItemStack item) {
        net.minecraft.server.v1_8_R3.ItemStack handle = CraftItemStack.asNMSCopy(item);
        if (handle.hasTag()) handle.setTag((NBTTagCompound) handle.getTag().clone());
        return CraftItemStack.asCraftMirror(handle);
    }

    public static ItemStack copyItem(ItemStack item) {
        if (item == null) return null;
        if (item.getClass() != ItemStack.class || item.getType() == Material.AIR || !item.hasItemMeta())
            return item.clone();
        return copy(item);
    }

    public static String encode(ItemStack[] items) throws IOException {
        return encode(items.length, Deflater.DEFAULT_COMPRESSION, (index, output) -> writeItem(items[index], output));
    }

    /**
     * Captures slot bytes on the inventory thread; the returned compression owns no live item or NBT.
     */
    public static Supplier<String> prepareEncoding(ItemStack[] items) throws IOException {
        byte[][] slots = new byte[items.length][];
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        DataOutputStream output = new DataOutputStream(buffer);
        for (int slot = 0; slot < items.length; slot++) {
            buffer.reset();
            writeItem(items[slot], output);
            slots[slot] = buffer.toByteArray();
        }
        return () -> {
            try {
                return encode(slots.length, Deflater.DEFAULT_COMPRESSION,
                        (slot, encoded) -> encoded.write(slots[slot])
                );
            } catch (IOException exception) {
                throw new IllegalStateException("Failed to encode detached inventory", exception);
            }
        };
    }

    private static String encode(
            int length,
            int compressionLevel,
            SlotWriter writer
    ) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream header = new DataOutputStream(bytes)) {
            header.writeInt(MAGIC);
            header.writeByte(VERSION);
            try (DataOutputStream output = new DataOutputStream(
                    new BufferedOutputStream(new InventoryGzipOutputStream(header, compressionLevel))
            )) {
                output.writeInt(length);
                for (int index = 0; index < length; index++) writer.write(index, output);
            }
        }
        return Base64.getEncoder().encodeToString(bytes.toByteArray());
    }

    private static void writeItem(ItemStack item, DataOutputStream output) throws IOException {
        output.writeBoolean(item != null);
        if (item == null) return;
        output.writeInt(item.getTypeId());
        output.writeInt(item.getAmount());
        output.writeShort(item.getDurability());
        net.minecraft.server.v1_8_R3.ItemStack handle = NmsItemStackAccess.read(item);
        NBTTagCompound tag = handle == null ? null : handle.getTag();
        output.writeBoolean(tag != null);
        if (tag != null) NmsItemStackAccess.write(tag, output, false);
    }

    private static final class InventoryGzipOutputStream extends GZIPOutputStream {
        private InventoryGzipOutputStream(OutputStream output, int compressionLevel) throws IOException {
            super(output);
            this.def.setLevel(compressionLevel);
        }
    }

    @FunctionalInterface
    private interface SlotWriter {
        void write(int index, DataOutputStream output) throws IOException;
    }

    /**
     * Reuses slot bytes and favors compression speed for live snapshots on the inventory thread.
     */
    public static final class SnapshotEncoder {
        private static final int MAX_CACHED_SLOT_BYTES = 512 * 1024;

        private final int compressionLevel;
        private ItemStack[] snapshot;
        private byte[][] cachedSlots;
        private String encoded;

        public SnapshotEncoder() {
            this(Deflater.BEST_SPEED);
        }

        private SnapshotEncoder(int compressionLevel) {
            this.compressionLevel = compressionLevel;
        }

        public static SnapshotEncoder withDefaultCompression() {
            return new SnapshotEncoder(Deflater.DEFAULT_COMPRESSION);
        }

        /**
         * Seeds a decoded, unmodified inventory with its original encoding on the inventory thread.
         */
        public void seed(ItemStack[] items, String encoded) {
            ItemStack[] snapshot = new ItemStack[items.length];
            for (int index = 0; index < items.length; index++) snapshot[index] = copyItem(items[index]);
            this.snapshot = snapshot;
            this.cachedSlots = new byte[items.length][];
            this.encoded = encoded;
        }

        public String encode(ItemStack[] items) throws IOException {
            int prefixLength = 0;
            if (this.snapshot != null) {
                int commonLength = Math.min(items.length, this.snapshot.length);
                while (prefixLength < commonLength
                        && NmsItemStackAccess.matches(items[prefixLength], this.snapshot[prefixLength])) {
                    prefixLength++;
                }
                if (prefixLength == items.length && items.length == this.snapshot.length) return this.encoded;
            }
            int firstChanged = prefixLength;

            ItemStack[] nextSnapshot = new ItemStack[items.length];
            byte[][] nextSlots = new byte[items.length][];
            ByteArrayOutputStream slotBuffer = new ByteArrayOutputStream();
            DataOutputStream slotOutput = new DataOutputStream(slotBuffer);
            int[] remaining = {MAX_CACHED_SLOT_BYTES};
            String nextEncoded = InventoryItemCodec.encode(
                    items.length,
                    this.compressionLevel,
                    (index, output) -> {
                        ItemStack item = items[index];
                        boolean unchanged = index < firstChanged;
                        if (index > firstChanged && this.snapshot != null && index < this.snapshot.length) {
                            unchanged = NmsItemStackAccess.matches(item, this.snapshot[index]);
                        }
                        nextSnapshot[index] = unchanged ? this.snapshot[index] : copyItem(item);
                        byte[] cached = unchanged ? this.cachedSlots[index] : null;
                        if (cached != null) {
                            output.write(cached);
                            if (cached.length <= remaining[0]) {
                                nextSlots[index] = cached;
                                remaining[0] -= cached.length;
                            }
                        } else if (item == null || remaining[0] == 0) {
                            writeItem(item, output);
                        } else {
                            slotBuffer.reset();
                            writeItem(item, slotOutput);
                            slotBuffer.writeTo(output);
                            if (slotBuffer.size() <= remaining[0]) {
                                nextSlots[index] = slotBuffer.toByteArray();
                                remaining[0] -= slotBuffer.size();
                            }
                        }
                    }
            );
            this.snapshot = nextSnapshot;
            this.cachedSlots = nextSlots;
            this.encoded = nextEncoded;
            return nextEncoded;
        }
    }

    /**
     * Parses detached NBT on an IO worker. Legacy Bukkit object streams are materialized on the main thread.
     */
    public static PreparedArray prepareArray(byte[] raw, BooleanSupplier active) throws IOException {
        if (raw.length >= 2 && (raw[0] & 255) == 0xac && (raw[1] & 255) == 0xed) return null;
        try (Reader input = new Reader(raw)) {
            DecodedSlot[] slots = new DecodedSlot[input.length()];
            for (int index = 0; index < slots.length; index++) {
                if (!active.getAsBoolean()) throw new CancellationException("Inventory preparation cancelled");
                slots[index] = input.readSlot();
            }
            input.finish();
            return new PreparedArray(slots, input.weight());
        }
    }

    public record PreparedArray(DecodedSlot[] slots, int weight) {
    }

    /**
     * Ownership passes from the decoder worker to the inventory thread before materialization.
     */
    public record DecodedSlot(
            int type,
            int amount,
            short durability,
            NBTTagCompound tag
    ) {
        public ItemStack materialize() throws IOException {
            Material material = Material.getMaterial(this.type);
            if (material == null) throw new IOException("Unknown inventory item type: " + this.type);
            if (material == Material.AIR) return new ItemStack(material, this.amount, this.durability);
            Item item = Item.getById(this.type);
            if (item == null) throw new IOException("Unknown inventory item type: " + this.type);
            net.minecraft.server.v1_8_R3.ItemStack handle =
                    new net.minecraft.server.v1_8_R3.ItemStack(item, this.amount, this.durability);
            handle.setTag(this.tag);
            return CraftItemStack.asCraftMirror(handle);
        }
    }

    public static final class Reader implements Closeable {
        private final DataInputStream input;
        private final BukkitObjectInputStream legacy;
        private final int length;
        private long weight;

        public Reader(byte[] raw) throws IOException {
            ByteArrayInputStream bytes = new ByteArrayInputStream(raw);
            if (raw.length >= 2 && (raw[0] & 255) == 0xac && (raw[1] & 255) == 0xed) {
                this.legacy = new BukkitObjectInputStream(bytes);
                this.input = null;
                this.length = this.legacy.readInt();
            } else {
                DataInputStream header = new DataInputStream(bytes);
                if (header.readInt() != MAGIC || header.readUnsignedByte() != VERSION)
                    throw new IOException("Unsupported inventory payload");
                this.input = new DataInputStream(new BufferedInputStream(new GZIPInputStream(bytes)));
                this.legacy = null;
                this.length = this.input.readInt();
            }
            if (this.length < 0 || this.length > 1_048_576) throw new IOException("Invalid inventory length");
            this.weight = 16L + 8L * this.length;
        }

        public int length() {
            return this.length;
        }

        public int weight() {
            return (int) Math.min(Integer.MAX_VALUE, this.weight);
        }

        public ItemStack read() throws IOException, ClassNotFoundException {
            if (this.legacy != null) {
                ItemStack item = (ItemStack) this.legacy.readObject();
                if (item != null) {
                    net.minecraft.server.v1_8_R3.ItemStack handle = NmsItemStackAccess.read(item);
                    this.weight += 128L + tagWeight(handle == null ? null : handle.getTag());
                }
                return item;
            }
            DecodedSlot slot = this.readSlot();
            if (slot == null) return null;
            return slot.materialize();
        }

        private DecodedSlot readSlot() throws IOException {
            if (!this.input.readBoolean()) return null;
            int type = this.input.readInt();
            int amount = this.input.readInt();
            short durability = this.input.readShort();
            NBTTagCompound tag = this.input.readBoolean() ? NBTCompressedStreamTools.a(this.input) : null;
            this.weight += 128L + tagWeight(tag);
            return new DecodedSlot(type, amount, durability, tag);
        }

        public void finish() throws IOException {
            if (this.input != null && this.input.read() != -1) throw new IOException("Trailing inventory payload");
            this.close();
        }

        @Override
        public void close() throws IOException {
            if (this.legacy != null) this.legacy.close();
            else this.input.close();
        }
    }

    private static long tagWeight(NBTBase tag) {
        if (tag == null) return 0L;
        if (tag instanceof NBTTagByteArray bytes) return 32L + bytes.c().length;
        if (tag instanceof NBTTagIntArray values) return 32L + 4L * values.c().length;
        if (tag instanceof NBTTagString value) return 64L + 2L * value.a_().length();
        if (tag instanceof NBTTagList values) {
            long weight = 48L + 8L * values.size();
            for (int index = 0; index < values.size(); index++) weight += tagWeight(values.g(index));
            return weight;
        }
        if (tag instanceof NBTTagCompound values) {
            long weight = 64L;
            for (String key : values.c()) weight += 96L + 2L * key.length() + tagWeight(values.get(key));
            return weight;
        }
        return 24L;
    }
}
