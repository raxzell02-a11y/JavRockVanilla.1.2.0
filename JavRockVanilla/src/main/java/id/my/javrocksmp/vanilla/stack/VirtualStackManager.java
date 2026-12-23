package id.my.javrocksmp.vanilla.stack;

import id.my.javrocksmp.vanilla.JavRockVanillaPlugin;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.inventory.DragType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.inventory.CraftingInventory;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class VirtualStackManager implements Listener {

    private final JavRockVanillaPlugin plugin;
    private final Map<UUID, Long> lastLeftClickTime = new HashMap<>();
    private final Map<UUID, Integer> lastLeftClickRawSlot = new HashMap<>();

    public VirtualStackManager(JavRockVanillaPlugin plugin) {
        this.plugin = plugin;
    }

    public int getMaxStack() {
        return Math.max(64, plugin.getConfig().getInt("stack.max-stack-size", 1000));
    }

    public boolean isStackableEligible(ItemStack item) {
        if (!plugin.getConfig().getBoolean("stack.enabled", true)) return false;
        if (item == null || item.getType().isAir()) return false;
        Material type = item.getType();
        if (type.getMaxStackSize() <= 1) return false;
        if (plugin.getConfig().getBoolean("stack.exclude-shulker-boxes", true) && type.name().endsWith("SHULKER_BOX")) {
            return false;
        }
        List<String> excluded = plugin.getConfig().getStringList("stack.excluded-materials");
        if (excluded.contains(type.name())) return false;

        ItemMeta meta = item.hasItemMeta() ? item.getItemMeta() : null;
        if (meta != null) {
            if (meta.getPersistentDataContainer().has(plugin.getBackpackIdKey(), PersistentDataType.STRING)) return false;
            if (meta.getPersistentDataContainer().has(plugin.getWaystoneKey(), PersistentDataType.BYTE)) return false;
            if (meta.getPersistentDataContainer().has(plugin.getBlastBookKey(), PersistentDataType.BYTE)) return false;
            if (plugin.getConfig().getBoolean("stack.exclude-damaged-items", true) && meta instanceof Damageable dmg && dmg.hasDamage()) {
                return false;
            }
        }
        return true;
    }

    public int getVirtualCount(ItemStack item) {
        if (item == null || item.getType().isAir()) return 0;
        if (!item.hasItemMeta()) return item.getAmount();
        Integer stored = item.getItemMeta().getPersistentDataContainer().get(plugin.getVirtualCountKey(), PersistentDataType.INTEGER);
        return stored != null ? Math.max(1, stored) : item.getAmount();
    }

    public void setVirtualCount(ItemStack item, int totalCount) {
        if (item == null || item.getType().isAir()) return;
        int clamped = Math.max(1, Math.min(getMaxStack(), totalCount));
        ItemMeta meta = item.hasItemMeta() ? item.getItemMeta() : Bukkit.getItemFactory().getItemMeta(item.getType());
        if (meta != null) {
            meta.getPersistentDataContainer().set(plugin.getVirtualCountKey(), PersistentDataType.INTEGER, clamped);

            List<Component> lore = meta.hasLore() ? new ArrayList<>(meta.lore()) : new ArrayList<>();
            lore.removeIf(line -> PlainTextComponentSerializer.plainText().serialize(line).startsWith("Stack: "));
            if (clamped > 1) {
                lore.add(Component.text("Stack: " + clamped + " / " + getMaxStack(), NamedTextColor.AQUA)
                        .decoration(TextDecoration.ITALIC, false));
            }
            meta.lore(lore);
            item.setItemMeta(meta);
        }

        // Keep vanilla amount <= 64 for Bedrock/Geyser packet safety
        item.setAmount(Math.min(64, clamped));
    }

    public ItemStack cloneWithCount(ItemStack source, int count) {
        ItemStack copy = source.clone();
        setVirtualCount(copy, count);
        return copy;
    }

    public boolean isSameVirtualType(ItemStack a, ItemStack b) {
        if (a == null || b == null || a.getType() != b.getType()) return false;
        ItemMeta ma = a.hasItemMeta() ? a.getItemMeta() : null;
        ItemMeta mb = b.hasItemMeta() ? b.getItemMeta() : null;
        if (ma == null && mb == null) return true;

        var vk = plugin.getVirtualCountKey();
        ItemMeta ca = ma != null ? ma.clone() : Bukkit.getItemFactory().getItemMeta(a.getType());
        ItemMeta cb = mb != null ? mb.clone() : Bukkit.getItemFactory().getItemMeta(b.getType());
        if (ca == null || cb == null) return false;

        ca.getPersistentDataContainer().remove(vk);
        cb.getPersistentDataContainer().remove(vk);

        List<Component> loreA = ca.hasLore() ? new ArrayList<>(ca.lore()) : new ArrayList<>();
        List<Component> loreB = cb.hasLore() ? new ArrayList<>(cb.lore()) : new ArrayList<>();
        loreA.removeIf(line -> PlainTextComponentSerializer.plainText().serialize(line).startsWith("Stack: "));
        loreB.removeIf(line -> PlainTextComponentSerializer.plainText().serialize(line).startsWith("Stack: "));
        ca.lore(loreA.isEmpty() ? null : loreA);
        cb.lore(loreB.isEmpty() ? null : loreB);

        return ca.equals(cb);
    }

    private void setCursorBoth(Player player, InventoryView view, ItemStack item) {
        ItemStack clean = (item == null || item.getType().isAir()) ? null : item;
        view.setCursor(clean);
        player.setItemOnCursor(clean);
    }

    private void syncInventory(Player player) {
        player.updateInventory();
        Bukkit.getScheduler().runTask(plugin, player::updateInventory);
    }

    private int mergeIntoInventory(Inventory inv, ItemStack incoming, int amountToAdd) {
        int max = getMaxStack();
        int remaining = amountToAdd;

        for (int i = 0; i < inv.getSize(); i++) {
            ItemStack slot = inv.getItem(i);
            if (slot == null || slot.getType().isAir()) continue;
            if (!isStackableEligible(slot) || !isSameVirtualType(slot, incoming)) continue;

            int current = getVirtualCount(slot);
            if (current < max) {
                int move = Math.min(max - current, remaining);
                setVirtualCount(slot, current + move);
                inv.setItem(i, slot);
                remaining -= move;
                if (remaining <= 0) return 0;
            }
        }

        for (int i = 0; i < inv.getSize(); i++) {
            ItemStack slot = inv.getItem(i);
            if (slot != null && !slot.getType().isAir()) continue;

            int move = Math.min(max, remaining);
            ItemStack placed = cloneWithCount(incoming, move);
            inv.setItem(i, placed);
            remaining -= move;
            if (remaining <= 0) return 0;
        }

        return remaining;
    }

    private boolean collectMatchingStacks(Player player, InventoryView view, ItemStack targetTemplate) {
        int max = getMaxStack();
        ItemStack cursor = view.getCursor();
        int cursorCount = (cursor != null && !cursor.getType().isAir()) ? getVirtualCount(cursor) : 0;
        if (cursorCount >= max) return false;

        int totalCollected = cursorCount;
        boolean changed = false;

        Inventory[] inventories = new Inventory[]{view.getTopInventory(), view.getBottomInventory()};
        for (Inventory inv : inventories) {
            if (inv == null || inv instanceof CraftingInventory) continue;
            for (int i = 0; i < inv.getSize(); i++) {
                ItemStack slot = inv.getItem(i);
                if (slot == null || slot.getType().isAir()) continue;
                if (!isStackableEligible(slot) || !isSameVirtualType(slot, targetTemplate)) continue;

                int slotCount = getVirtualCount(slot);
                int space = max - totalCollected;
                if (space <= 0) break;

                int take = Math.min(space, slotCount);
                totalCollected += take;
                changed = true;

                int left = slotCount - take;
                if (left <= 0) {
                    inv.setItem(i, null);
                } else {
                    inv.setItem(i, cloneWithCount(slot, left));
                }
            }
        }

        if (!changed) return false;

        setCursorBoth(player, view, cloneWithCount(targetTemplate, totalCollected));
        syncInventory(player);
        return true;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent event) {
        if (!(event.getEntity() instanceof Player player)) return;
        Item itemEntity = event.getItem();
        ItemStack incoming = itemEntity.getItemStack();
        if (!isStackableEligible(incoming)) return;

        int incomingAmount = getVirtualCount(incoming);
        Inventory inv = player.getInventory();
        int remaining = mergeIntoInventory(inv, incoming, incomingAmount);

        event.setCancelled(true);
        if (remaining <= 0) {
            itemEntity.remove();
        } else {
            itemEntity.setItemStack(cloneWithCount(incoming, remaining));
        }
        syncInventory(player);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        Player player = event.getPlayer();
        EquipmentSlot handSlot = event.getHand();
        ItemStack item = player.getInventory().getItem(handSlot);
        if (!isStackableEligible(item)) return;

        int total = getVirtualCount(item);
        if (total <= 1) return;

        int nextTotal = total - 1;
        Bukkit.getScheduler().runTask(plugin, () -> {
            ItemStack current = player.getInventory().getItem(handSlot);
            if (current == null || current.getType().isAir()) return;
            if (nextTotal <= 0) {
                player.getInventory().setItem(handSlot, null);
            } else {
                setVirtualCount(current, nextTotal);
                player.getInventory().setItem(handSlot, current);
            }
            player.updateInventory();
        });
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onCraftItem(CraftItemEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) return;
        CraftingInventory matrix = event.getInventory();
        ItemStack recipeResult = event.getRecipe().getResult();
        if (recipeResult == null || recipeResult.getType().isAir()) return;

        ItemStack[] contents = matrix.getMatrix();
        int minVirtualIngredients = Integer.MAX_VALUE;
        boolean hasVirtualIngredient = false;

        for (ItemStack ingredient : contents) {
            if (ingredient == null || ingredient.getType().isAir()) continue;
            if (isStackableEligible(ingredient)) {
                int vc = getVirtualCount(ingredient);
                if (vc > ingredient.getAmount()) {
                    hasVirtualIngredient = true;
                }
                minVirtualIngredients = Math.min(minVirtualIngredients, vc);
            }
        }

        if (!hasVirtualIngredient) return;

        event.setCancelled(true);
        InventoryView view = event.getView();
        int max = getMaxStack();
        int perCraftOutput = Math.max(1, recipeResult.getAmount());

        int craftTimes = event.isShiftClick() ? Math.max(1, minVirtualIngredients) : 1;
        int totalOutput = Math.min(max, perCraftOutput * craftTimes);

        for (int i = 0; i < contents.length; i++) {
            ItemStack ing = contents[i];
            if (ing == null || ing.getType().isAir()) continue;
            int cur = getVirtualCount(ing);
            int next = cur - craftTimes;
            if (next <= 0) {
                contents[i] = null;
            } else {
                contents[i] = isStackableEligible(ing) ? cloneWithCount(ing, next) : setVanillaCount(ing.clone(), next);
            }
        }
        matrix.setMatrix(contents);

        if (event.isShiftClick()) {
            int left = mergeIntoInventory(player.getInventory(), recipeResult, totalOutput);
            if (left > 0) {
                player.getWorld().dropItemNaturally(player.getLocation(), cloneWithCount(recipeResult, left));
            }
        } else {
            ItemStack cursor = view.getCursor();
            boolean hasCursor = cursor != null && !cursor.getType().isAir();
            if (!hasCursor) {
                setCursorBoth(player, view, cloneWithCount(recipeResult, totalOutput));
            } else if (isSameVirtualType(cursor, recipeResult)) {
                int curCursor = getVirtualCount(cursor);
                int move = Math.min(max - curCursor, totalOutput);
                setCursorBoth(player, view, cloneWithCount(cursor, curCursor + move));
                int rem = totalOutput - move;
                if (rem > 0) {
                    int left = mergeIntoInventory(player.getInventory(), recipeResult, rem);
                    if (left > 0) {
                        player.getWorld().dropItemNaturally(player.getLocation(), cloneWithCount(recipeResult, left));
                    }
                }
            } else {
                int left = mergeIntoInventory(player.getInventory(), recipeResult, totalOutput);
                if (left > 0) {
                    player.getWorld().dropItemNaturally(player.getLocation(), cloneWithCount(recipeResult, left));
                }
            }
        }

        syncInventory(player);
    }

    private ItemStack setVanillaCount(ItemStack item, int amount) {
        item.setAmount(Math.max(1, Math.min(item.getMaxStackSize(), amount)));
        return item;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.
