package cn.mythicland.framework.bukkit.inventory;

import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class InventoryItemsTest {
    @Test
    void unchangedSlotsReuseTheSourceArray() {
        ItemStack[] source = {new ItemStack(Material.STONE), null};

        assertSame(source, InventoryItems.update(source, item -> item));
        ItemStack[] empty = {};
        assertSame(empty, InventoryItems.update(empty, item -> item));
    }

    @Test
    void replacementsVisitEverySlotOnceAndLeaveSourceSlotsUntouched() {
        ItemStack stone = new ItemStack(Material.STONE);
        ItemStack dirt = new ItemStack(Material.DIRT);
        ItemStack[] source = {stone, null, dirt};
        List<ItemStack> visited = new ArrayList<>();

        ItemStack[] updated = InventoryItems.update(source, item -> {
            visited.add(item);
            if (item == stone) return item;
            if (item == null) return new ItemStack(Material.GOLD_INGOT);
            return null;
        });

        assertEquals(3, visited.size());
        assertSame(stone, visited.get(0));
        assertNull(visited.get(1));
        assertSame(dirt, visited.get(2));
        assertNotSame(source, updated);
        assertSame(stone, updated[0]);
        assertEquals(Material.GOLD_INGOT, updated[1].getType());
        assertNull(updated[2]);
        assertNull(source[1]);
        assertSame(dirt, source[2]);
    }
}
