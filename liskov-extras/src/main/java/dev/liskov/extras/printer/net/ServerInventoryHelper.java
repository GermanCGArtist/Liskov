package dev.liskov.extras.printer.net;

import net.minecraft.core.NonNullList;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.ItemTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.Bees;
import net.minecraft.world.item.component.BundleContents;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.level.block.ShulkerBoxBlock;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Atomic survival inventory and nested Shulker Box item sourcing for {@link ServerPrinterEngine}
 * and client-side candidate pre-filtering.
 */
public final class ServerInventoryHelper {
    public record Requirement(Item item, int count) {}

    private ServerInventoryHelper() {}

    /**
     * Checks whether {@code inv} contains all {@code reqs} across hotbar (0..8), main (9..35),
     * offhand ({@link Inventory#SLOT_OFFHAND}), and optionally single-stacked Shulker Boxes.
     */
    public static boolean hasAll(Inventory inv, List<Requirement> reqs, boolean allowShulkers) {
        if (inv == null || reqs == null || reqs.isEmpty()) return true;
        Map<Item, Integer> needed = aggregate(reqs);
        if (needed.isEmpty()) return true;

        Map<Item, Integer> remaining = new LinkedHashMap<>(needed);
        for (int slot = 0; slot < 36; slot++) {
            subtractFromStack(inv.getItem(slot), remaining);
            if (remaining.isEmpty()) return true;
        }
        subtractFromStack(inv.getItem(Inventory.SLOT_OFFHAND), remaining);
        if (remaining.isEmpty()) return true;

        if (allowShulkers) {
            for (int slot = 0; slot < 36; slot++) {
                subtractFromShulker(inv.getItem(slot), remaining);
                if (remaining.isEmpty()) return true;
            }
            subtractFromShulker(inv.getItem(Inventory.SLOT_OFFHAND), remaining);
        }
        return remaining.isEmpty();
    }

    /**
     * Atomically consumes all {@code reqs} from {@code player}'s inventory (and Shulker Boxes if allowed).
     * Never partially consumes if any requirement is missing.
     */
    public static boolean consumeAll(ServerPlayer player, List<Requirement> reqs, boolean allowShulkers) {
        if (player == null) return false;
        Inventory inv = player.getInventory();
        if (!hasAll(inv, reqs, allowShulkers)) return false;

        Map<Item, Integer> needed = aggregate(reqs);
        if (needed.isEmpty()) return true;

        // 1. Hotbar (0..8) then Main (9..35)
        for (int slot = 0; slot < 36 && !needed.isEmpty(); slot++) {
            consumeFromSlot(inv, slot, needed);
        }
        // 2. Offhand
        if (!needed.isEmpty()) {
            consumeFromSlot(inv, Inventory.SLOT_OFFHAND, needed);
        }
        // 3. Shulker Boxes in inventory + offhand
        if (allowShulkers && !needed.isEmpty()) {
            for (int slot = 0; slot < 36 && !needed.isEmpty(); slot++) {
                consumeFromShulker(inv.getItem(slot), needed);
            }
            if (!needed.isEmpty()) {
                consumeFromShulker(inv.getItem(Inventory.SLOT_OFFHAND), needed);
            }
        }
        return needed.isEmpty();
    }

    public static ItemStack findTool(Inventory inv, TagKey<Item> toolTag) {
        if (inv == null || toolTag == null) return ItemStack.EMPTY;
        for (int slot = 0; slot < 36; slot++) {
            ItemStack st = inv.getItem(slot);
            if (isUsableTool(st, toolTag)) return st;
        }
        ItemStack off = inv.getItem(Inventory.SLOT_OFFHAND);
        return isUsableTool(off, toolTag) ? off : ItemStack.EMPTY;
    }

    public static void damageTool(ServerPlayer player, ServerLevel level, ItemStack tool) {
        if (player == null || level == null || tool == null || tool.isEmpty()) return;
        tool.hurtAndBreak(1, level, player, broken -> {});
    }

    public static void syncInventory(ServerPlayer player) {
        if (player == null) return;
        player.getInventory().setChanged();
        player.inventoryMenu.broadcastChanges();
        if (player.containerMenu != player.inventoryMenu) {
            player.containerMenu.broadcastChanges();
        }
    }

    /**
     * Snapshots total item counts across hotbar, main inventory, offhand, and (if enabled) Shulker Boxes.
     */
    public static Map<Item, Integer> snapshotCounts(Inventory inv, boolean allowShulkers) {
        Map<Item, Integer> counts = new HashMap<>();
        if (inv == null) return counts;
        for (int slot = 0; slot < 36; slot++) {
            addStackCount(inv.getItem(slot), counts);
        }
        addStackCount(inv.getItem(Inventory.SLOT_OFFHAND), counts);
        if (allowShulkers) {
            for (int slot = 0; slot < 36; slot++) {
                addShulkerCounts(inv.getItem(slot), counts);
            }
            addShulkerCounts(inv.getItem(Inventory.SLOT_OFFHAND), counts);
        }
        return counts;
    }

    /**
     * Computes a lightweight fingerprint of all Shulker Box item contents in {@code inv}
     * so client-side rejection caches invalidate immediately when shulkers are added, moved, or updated.
     */
    public static int shulkerFingerprint(Inventory inv) {
        if (inv == null) return 0;
        int h = 1;
        for (int slot = 0; slot < 36; slot++) {
            ItemStack st = inv.getItem(slot);
            if (isSingleShulkerBox(st)) {
                ItemContainerContents c = st.get(DataComponents.CONTAINER);
                h = 31 * h + slot;
                h = 31 * h + (c == null ? 0 : c.hashCode());
            }
        }
        ItemStack off = inv.getItem(Inventory.SLOT_OFFHAND);
        if (isSingleShulkerBox(off)) {
            ItemContainerContents c = off.get(DataComponents.CONTAINER);
            h = 31 * h + Inventory.SLOT_OFFHAND;
            h = 31 * h + (c == null ? 0 : c.hashCode());
        }
        return h;
    }

    /**
     * Returns {@code true} only for plain consumable stacks. Shulker Boxes never are, empty or not: they
     * are the player's storage, and placing one as a plain block destroys what is inside. Bundles and
     * Beehives that hold something are not used either.
     */
    public static boolean isConsumableBuildingStack(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        if (isShulkerBoxItem(stack)) return false;
        ItemContainerContents container = stack.get(DataComponents.CONTAINER);
        if (container != null && container.size() > 0) return false;
        BundleContents bundle = stack.get(DataComponents.BUNDLE_CONTENTS);
        if (bundle != null && !bundle.isEmpty()) return false;
        Bees bees = stack.get(DataComponents.BEES);
        if (bees != null && !bees.bees().isEmpty()) return false;
        return true;
    }

    private static void addStackCount(ItemStack stack, Map<Item, Integer> counts) {
        if (!isConsumableBuildingStack(stack)) return;
        counts.merge(stack.getItem(), stack.getCount(), Integer::sum);
    }

    private static void addShulkerCounts(ItemStack shulker, Map<Item, Integer> counts) {
        if (!isSingleShulkerBox(shulker)) return;
        ItemContainerContents contents = shulker.get(DataComponents.CONTAINER);
        if (contents == null || contents.size() == 0) return;
        for (ItemStack copy : (Iterable<ItemStack>) contents.nonEmptyItemCopyStream()::iterator) {
            addStackCount(copy, counts);
        }
    }

    private static boolean isUsableTool(ItemStack st, TagKey<Item> toolTag) {
        if (st == null || st.isEmpty() || !st.is(toolTag)) return false;
        return !st.isDamageableItem() || st.getDamageValue() < st.getMaxDamage();
    }

    private static Map<Item, Integer> aggregate(List<Requirement> reqs) {
        Map<Item, Integer> map = new LinkedHashMap<>();
        for (Requirement r : reqs) {
            if (r == null || r.item() == null || r.count() <= 0) continue;
            map.merge(r.item(), r.count(), Integer::sum);
        }
        return map;
    }

    private static void subtractFromStack(ItemStack stack, Map<Item, Integer> remaining) {
        if (!isConsumableBuildingStack(stack)) return;
        Integer need = remaining.get(stack.getItem());
        if (need == null) return;
        int left = need - stack.getCount();
        if (left <= 0) remaining.remove(stack.getItem());
        else remaining.put(stack.getItem(), left);
    }

    private static void subtractFromShulker(ItemStack shulker, Map<Item, Integer> remaining) {
        if (!isSingleShulkerBox(shulker)) return;
        ItemContainerContents contents = shulker.get(DataComponents.CONTAINER);
        if (contents == null || contents.size() == 0) return;
        for (ItemStack copy : (Iterable<ItemStack>) contents.nonEmptyItemCopyStream()::iterator) {
            subtractFromStack(copy, remaining);
            if (remaining.isEmpty()) return;
        }
    }

    private static void consumeFromSlot(Inventory inv, int slot, Map<Item, Integer> needed) {
        ItemStack stack = inv.getItem(slot);
        if (!isConsumableBuildingStack(stack)) return;
        Integer need = needed.get(stack.getItem());
        if (need == null) return;

        Item item = stack.getItem(); // read before shrinking: an emptied stack reports AIR
        int take = Math.min(need, stack.getCount());
        stack.shrink(take);
        if (stack.isEmpty()) {
            inv.setItem(slot, ItemStack.EMPTY);
        }
        int left = need - take;
        if (left <= 0) needed.remove(item);
        else needed.put(item, left);
    }

    private static void consumeFromShulker(ItemStack shulker, Map<Item, Integer> needed) {
        if (!isSingleShulkerBox(shulker)) return;
        ItemContainerContents contents = shulker.get(DataComponents.CONTAINER);
        if (contents == null || contents.size() == 0) return;

        int cap = Math.max(27, contents.size());
        NonNullList<ItemStack> slots = NonNullList.withSize(cap, ItemStack.EMPTY);
        contents.copyInto(slots);

        boolean changed = false;
        for (int i = 0; i < slots.size() && !needed.isEmpty(); i++) {
            ItemStack st = slots.get(i);
            if (!isConsumableBuildingStack(st)) continue;
            Integer need = needed.get(st.getItem());
            if (need == null) continue;

            Item item = st.getItem(); // read before shrinking: an emptied stack reports AIR
            int take = Math.min(need, st.getCount());
            st.shrink(take);
            if (st.isEmpty()) {
                slots.set(i, ItemStack.EMPTY);
            }
            changed = true;
            int left = need - take;
            if (left <= 0) needed.remove(item);
            else needed.put(item, left);
        }

        if (changed) {
            shulker.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(slots));
        }
    }

    public static boolean isShulkerBoxItem(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        if (stack.is(ItemTags.SHULKER_BOXES)) return true;
        return stack.getItem() instanceof BlockItem bi && bi.getBlock() instanceof ShulkerBoxBlock;
    }

    private static boolean isSingleShulkerBox(ItemStack stack) {
        return stack != null && stack.getCount() == 1 && isShulkerBoxItem(stack);
    }
}
