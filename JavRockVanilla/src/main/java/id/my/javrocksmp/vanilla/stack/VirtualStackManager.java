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
        if (!(event.getWhoClicked() instanceof Player player)) return;
        InventoryView view = event.getView();

        if (event.getClickedInventory() instanceof CraftingInventory && event.getSlotType() == InventoryType.SlotType.RESULT) {
            return;
        }

        Inventory clickedInv = event.getClickedInventory();
        int slot = event.getSlot();
        ItemStack cursor = view.getCursor();
        ItemStack current = event.getCurrentItem();
        boolean hasCursor = cursor != null && !cursor.getType().isAir();
        boolean hasCurrent = current != null && !current.getType().isAir();

        // Double click / collect to cursor
        if (event.getClick() == ClickType.DOUBLE_CLICK || event.getAction() == InventoryAction.COLLECT_TO_CURSOR) {
            ItemStack template = hasCursor ? cursor : (hasCurrent ? current : null);
            if (template != null && isStackableEligible(template)) {
                event.setCancelled(true);
                collectMatchingStacks(player, view, template);
            }
            return;
        }

        // Fast double-left-click gather
        if (event.getClick() == ClickType.LEFT) {
            UUID uuid = player.getUniqueId();
            long now = System.currentTimeMillis();
            int rawSlot = event.getRawSlot();
            Long prevTime = lastLeftClickTime.get(uuid);
            Integer prevSlot = lastLeftClickRawSlot.get(uuid);
            lastLeftClickTime.put(uuid, now);
            lastLeftClickRawSlot.put(uuid, rawSlot);

            ItemStack template = hasCursor ? cursor : (hasCurrent ? current : null);
            if (prevTime != null && prevSlot != null && prevSlot == rawSlot && (now - prevTime) <= 350L
                    && template != null && isStackableEligible(template)
                    && (!hasCursor || !hasCurrent || isSameVirtualType(cursor, current))) {
                event.setCancelled(true);
                collectMatchingStacks(player, view, template);
                return;
            }
        }

        // Shift-click transfer
        if (event.isShiftClick() && hasCurrent && isStackableEligible(current) && clickedInv != null) {
            Inventory top = view.getTopInventory();
            Inventory bottom = view.getBottomInventory();
            Inventory target = clickedInv.equals(top) ? bottom : top;

            if (target != null && target != clickedInv && !(target instanceof CraftingInventory)) {
                int amount = getVirtualCount(current);
                int left = mergeIntoInventory(target, current, amount);
                if (left < amount) {
                    event.setCancelled(true);
                    clickedInv.setItem(slot, left <= 0 ? null : cloneWithCount(current, left));
                    syncInventory(player);
                    return;
                }
            }
        }

        // Right-click on empty cursor + virtual stack => split half
        if (!hasCursor && hasCurrent && isStackableEligible(current) && event.getClick() == ClickType.RIGHT) {
            int curCount = getVirtualCount(current);
            if (curCount > 1 && clickedInv != null) {
                int take = (curCount + 1) / 2;
                int keep = curCount - take;
                event.setCancelled(true);
                setCursorBoth(player, view, cloneWithCount(current, take));
                clickedInv.setItem(slot, keep <= 0 ? null : cloneWithCount(current, keep));
                syncInventory(player);
                return;
            }
        }

        // Right-click with virtual cursor on empty slot => place 1, decrement cursor (remove if 0)
        if (hasCursor && !hasCurrent && isStackableEligible(cursor) && event.getClick() == ClickType.RIGHT) {
            int curCount = getVirtualCount(cursor);
            if (clickedInv != null) {
                event.setCancelled(true);
                clickedInv.setItem(slot, cloneWithCount(cursor, 1));
                if (curCount <= 1) {
                    setCursorBoth(player, view, null);
                } else {
                    setCursorBoth(player, view, cloneWithCount(cursor, curCount - 1));
                }
                syncInventory(player);
                return;
            }
        }

        if (!hasCursor || !hasCurrent) return;
        if (!isStackableEligible(cursor) || !isStackableEligible(current)) return;
        if (!isSameVirtualType(cursor, current)) return;

        int max = getMaxStack();
        int curCount = getVirtualCount(current);
        int addCount = getVirtualCount(cursor);

        // Right-click same virtual type => add 1 to slot, subtract 1 from cursor (remove if 0)
        if (event.getClick() == ClickType.RIGHT && curCount < max && clickedInv != null) {
            event.setCancelled(true);
            clickedInv.setItem(slot, cloneWithCount(current, curCount + 1));
            if (addCount <= 1) {
                setCursorBoth(player, view, null);
            } else {
                setCursorBoth(player, view, cloneWithCount(cursor, addCount - 1));
            }
            syncInventory(player);
            return;
        }

        // Left-click same virtual type => merge into slot, subtract moved amount from cursor (remove if 0)
        if (event.getClick() == ClickType.LEFT && curCount < max && clickedInv != null) {
            event.setCancelled(true);
            int move = Math.min(max - curCount, addCount);
            clickedInv.setItem(slot, cloneWithCount(current, curCount + move));
            int rem = addCount - move;
            setCursorBoth(player, view, rem <= 0 ? null : cloneWithCount(cursor, rem));
            syncInventory(player);
            return;
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInventoryDrag(InventoryDragEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) return;

        ItemStack oldCursor = event.getOldCursor();
        if (!isStackableEligible(oldCursor)) return;

        int cursorTotal = getVirtualCount(oldCursor);
        if (cursorTotal <= 0) return;

        Map<Integer, ItemStack> newItems = event.getNewItems();
        if (newItems.isEmpty()) return;

        InventoryView view = event.getView();
        int max = getMaxStack();
        DragType type = event.getType();

        List<Integer> validSlots = new ArrayList<>();
        Map<Integer, Integer> existingCounts = new LinkedHashMap<>();
        for (Integer rawSlot : newItems.keySet()) {
            if (rawSlot == 0 && view.getTopInventory() instanceof CraftingInventory) continue;
            ItemStack existing = view.getItem(rawSlot);
            boolean empty = existing == null || existing.getType().isAir();
            if (empty) {
                validSlots.add(rawSlot);
                existingCounts.put(rawSlot, 0);
            } else if (isStackableEligible(existing) && isSameVirtualType(existing, oldCursor)) {
                int cur = getVirtualCount(existing);
                if (cur < max) {
                    validSlots.add(rawSlot);
                    existingCounts.put(rawSlot, cur);
                }
            }
        }

        if (validSlots.isEmpty()) {
            event.setCancelled(true);
            return;
        }

        event.setCancelled(true);

        int remaining = cursorTotal;

        if (type == DragType.SINGLE) {
            for (Integer rawSlot : validSlots) {
                if (remaining <= 0) break;
                int cur = existingCounts.get(rawSlot);
                int space = max - cur;
                if (space <= 0) continue;
                int add = Math.min(1, Math.min(space, remaining));
                view.setItem(rawSlot, cloneWithCount(oldCursor, cur + add));
                remaining -= add;
            }
        } else if (type == DragType.EVEN) {
            int slotCount = validSlots.size();
            int baseShare = remaining / slotCount;
            if (baseShare <= 0) {
                setCursorBoth(player, view, cloneWithCount(oldCursor, remaining));
                syncInventory(player);
                return;
            }
            for (Integer rawSlot : validSlots) {
                int cur = existingCounts.get(rawSlot);
                int space = max - cur;
                int add = Math.min(baseShare, space);
                if (add > 0) {
                    view.setItem(rawSlot, cloneWithCount(oldCursor, cur + add));
                    remaining -= add;
                }
            }
        } else {
            return;
        }

        setCursorBoth(player, view, remaining <= 0 ? null : cloneWithCount(oldCursor, remaining));
        syncInventory(player);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent event) {
        Item itemEntity = event.getItemDrop();
        ItemStack dropped = itemEntity.getItemStack();
        if (!isStackableEligible(dropped)) return;

        Player player = event.getPlayer();
        int slot = player.getInventory().getHeldItemSlot();
        ItemStack hand = player.getInventory().getItem(slot);
        if (hand == null || hand.getType().isAir() || !isSameVirtualType(hand, dropped)) return;

        int handTotal = getVirtualCount(hand);
        int droppedTotal = getVirtualCount(dropped);
        boolean fullStackDrop = droppedTotal > 1 || handTotal <= 1;

        if (fullStackDrop) {
            itemEntity.setItemStack(cloneWithCount(hand, handTotal));
            player.getInventory().setItem(slot, null);
        } else {
            itemEntity.setItemStack(cloneWithCount(hand, 1));
            int next = handTotal - 1;
            player.getInventory().setItem(slot, next <= 0 ? null : cloneWithCount(hand, next));
        }

        syncInventory(player);
    }
}
```[cite: 46]

### Bagian yang Harus Diubah di File Kamu
* **Lokasi file:** `JavRockVanilla/src/main/java/id/my/javrocksmp/vanilla/stack/VirtualStackManager.java`[cite: 46].
* **Helper sinkronisasi (`setCursorBoth` & `syncInventory`):** Mengatur `view.setCursor` dan `player.setItemOnCursor` sekaligus, lalu memaksa `updateInventory()` langsung dan di tick berikutnya[cite: 46].
* **Event `onCraftItem`:** Menggunakan `event.getView()` serta `setCursorBoth` + `syncInventory` agar hasil craft dan sisa bahan tidak nyangkut[cite: 46].
* **Event `onInventoryClick`:** Menulis langsung ke `clickedInv.setItem(slot, ...)` untuk shift-click, split setengah, taruh 1, tambah 1, dan merge klik kiri, lalu mengosongkan kursor saat habis[cite: 46].
* **Event `onInventoryDrag` & `onDrop`:** Menyeragamkan penghapusan kursor (`null`) saat sisa `0` serta membedakan drop penuh (`Ctrl+Q`) dan drop 1 (`Q`)[cite: 46].
* **Bagian paling bawah:** Pastikan **tidak ada** baris ```` ``` ```` atau teks penjelasan setelah kurung kurawal `}` penutup kelas (ini yang bikin `javac` gagal di baris 580).
