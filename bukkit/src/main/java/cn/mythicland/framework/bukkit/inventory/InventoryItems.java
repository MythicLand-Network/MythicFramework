package cn.mythicland.framework.bukkit.inventory;

import org.bukkit.inventory.ItemStack;

import java.util.function.UnaryOperator;

public final class InventoryItems {
    private InventoryItems() {}

    /**
     * Visits every slot, including nulls, once in order. The update must not mutate its input.
     * Return the original item when unchanged. The array is copied only on the first replacement;
     * unchanged item references remain shared with the source.
     */
    public static ItemStack[] update(ItemStack[] items, UnaryOperator<ItemStack> update) {
        ItemStack[] result = items;
        for (int slot = 0; slot < items.length; slot++) {
            ItemStack item = update.apply(items[slot]);
            if (item == items[slot]) continue;
            if (result == items) result = items.clone();
            result[slot] = item;
        }
        return result;
    }
}
