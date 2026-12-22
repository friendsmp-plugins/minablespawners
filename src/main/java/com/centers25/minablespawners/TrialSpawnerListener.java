package com.centers25.minablespawners;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Chunk;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Chest;
import org.bukkit.block.Container;
import org.bukkit.block.TrialSpawner;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.ItemSpawnEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.loot.Lootable;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

final class TrialSpawnerListener implements Listener {
    private record Mined(UUID id, ItemStack item) {
    }

    private record Placement(Player player, ItemStack item, SpawnerItems.Spawner spawner) {
    }

    private final TrialMinerPlugin plugin;
    private final SpawnerBackups backups;
    private final SpawnerMining mining;
    private final TrialMobs mobs;
    private final Map<BlockBreakEvent, Mined> breaking = new HashMap<>();
    private final Map<Location, Placement> placing = new HashMap<>();

    TrialSpawnerListener(TrialMinerPlugin plugin, SpawnerBackups backups, SpawnerMining mining,
                         TrialMobs mobs) {
        this.plugin = plugin;
        this.backups = backups;
        this.mining = mining;
        this.mobs = mobs;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        Block block = event.getBlock();
        if (block.getType() != Material.TRIAL_SPAWNER) {
            return;
        }
        Player player = event.getPlayer();
        if (player.getGameMode() == GameMode.SURVIVAL && mining.isMining(player)
                || placing.containsKey(block.getLocation())) {
            event.setCancelled(true);
            return;
        }
        mining.stop(player);
        if (!mining.mayMine(player)) {
            event.setCancelled(true);
            return;
        }
        if (!mining.isMineable(block)) {
            event.setCancelled(true);
            SpawnerMining.sendRefusal(player, block);
            return;
        }
        try {
            breaking.put(event, prepare(block, player));
            event.setDropItems(false);
            event.setExpToDrop(0);
        } catch (IOException | RuntimeException error) {
            event.setCancelled(true);
            plugin.log().error("Refused to mine the trial spawner at " + TrialMinerPlugin.describe(block.getLocation())
                    + " because it could not be saved safely.", error);
            tell(player, "This spawner could not be saved safely, so it was left in place. Please tell an administrator.");
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onBreakDecided(BlockBreakEvent event) {
        Mined mined = breaking.remove(event);
        if (mined == null) {
            return;
        }
        if (event.isCancelled()) {
            backups.discard(mined.id());
            mobs.forget(mined.id());
            return;
        }
        Block block = event.getBlock();
        Player player = event.getPlayer();
        World world = block.getWorld();
        Location center = block.getLocation().toCenterLocation();
        if (plugin.getConfig().getBoolean("break-effect", true)) {
            world.spawnParticle(Particle.BLOCK, center, 30, 0.3, 0.3, 0.3, block.getBlockData());
            world.playSound(center, block.getBlockData().getSoundGroup().getBreakSound(), 1f, 1f);
        }
        if (player.getGameMode() != GameMode.CREATIVE || plugin.getConfig().getBoolean("drop-in-creative", true)) {
            Item drop = world.dropItemNaturally(center, mined.item());
            if (!drop.isValid() && !player.getInventory().addItem(mined.item()).isEmpty()) {
                plugin.log().warn("The drop of trial spawner " + mined.id() + " was blocked. Restore it with "
                        + "/mineablespawners restore " + mined.id() + " " + player.getName() + ".");
            }
        }
        plugin.log().debug("Mined trial spawner " + mined.id() + " at "
                + TrialMinerPlugin.describe(block.getLocation()) + " for " + player.getName() + ".");
    }

    private Mined prepare(Block block, Player player) throws IOException {
        if (!(block.getState() instanceof TrialSpawner state)
                || !(block.getBlockData() instanceof org.bukkit.block.data.type.TrialSpawner data)) {
            throw new IllegalStateException("The block has no trial spawner data");
        }
        UUID id = UUID.randomUUID();
        long remaining = Math.max(0L, state.getCooldownEnd() - block.getWorld().getGameTime());
        int length = state.getCooldownLength() > 0 ? state.getCooldownLength() : SpawnerItems.DEFAULT_COOLDOWN_TICKS;
        ItemStack item = SpawnerItems.create(state, data.getTrialSpawnerState(), id, remaining, length);
        SpawnerItems.Spawner spawner = SpawnerItems.read(item);
        SpawnerBackups.Backup backup = SpawnerBackups.of(id, item, spawner,
                SpawnerBackups.origin(player, block.getLocation()));

        SpawnerItems.Spawner reloaded = SpawnerItems.read(backup.stack());
        if (reloaded == null || !id.equals(reloaded.id()) || reloaded.cooldownRemaining() != remaining
                || reloaded.phase() != data.getTrialSpawnerState()
                || reloaded.ominous() != state.isOminous()
                || !SpawnerItems.sameSpawner(spawner.state(), reloaded.state())
                || !SpawnerItems.mobName(state, state.isOminous()).equals(backup.mob())) {
            throw new IllegalStateException("The spawner item does not match the block");
        }
        backups.saveNow(backup);
        if (TrialProgress.available()) {
            mobs.detach(id, TrialProgress.of(state).mobs());
        }
        return new Mined(id, item);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        if (event.getBlockPlaced().getType() != Material.TRIAL_SPAWNER || !SpawnerItems.isManaged(event.getItemInHand())) {
            return;
        }
        SpawnerItems.Spawner spawner = resolve(event.getItemInHand());
        if (spawner.damaged()) {
            event.setCancelled(true);
            plugin.log().warn("Blocked " + event.getPlayer().getName() + " from placing trial spawner " + spawner.id()
                    + ": its data is missing and there is no backup.");
            tell(event.getPlayer(), "This spawner's data is damaged. Keep the item and tell an administrator.");
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlaced(BlockPlaceEvent event) {
        if (event.getBlockPlaced().getType() != Material.TRIAL_SPAWNER || !SpawnerItems.isManaged(event.getItemInHand())) {
            return;
        }
        ItemStack item = event.getItemInHand().asQuantity(1);
        backUp(item);
        Location location = event.getBlockPlaced().getLocation();
        placing.put(location, new Placement(event.getPlayer(), item, resolve(item)));
        plugin.getServer().getScheduler().runTask(plugin, () -> finishPlacement(location));
    }

    void finishPlacements() {
        List.copyOf(placing.keySet()).forEach(this::finishPlacement);
    }

    private void finishPlacement(Location location) {
        Placement placement = placing.remove(location);
        if (placement == null || location.getBlock().getType() != Material.TRIAL_SPAWNER) {
            return;
        }
        Player player = placement.player();
        SpawnerItems.Spawner spawner = placement.spawner();
        try {
            restore(location.getBlock(), spawner);
            backups.markPlaced(spawner.id(), player.getName() + " placed at " + TrialMinerPlugin.describe(location));
            plugin.log().debug("Placed trial spawner " + spawner.id() + " at " + TrialMinerPlugin.describe(location) + ".");
        } catch (RuntimeException error) {
            plugin.log().error("Could not restore trial spawner " + spawner.id() + " at "
                    + TrialMinerPlugin.describe(location) + "; returning the item.", error);
            location.getBlock().setType(Material.AIR);
            if (player.getGameMode() != GameMode.CREATIVE) {
                location.getWorld().dropItem(location.toCenterLocation(), placement.item());
            }
            tell(player, "This spawner could not be restored, so the item was returned. Please tell an administrator.");
        }
    }

    private void restore(Block block, SpawnerItems.Spawner spawner) {
        boolean ominous = spawner.ominous() && plugin.getConfig().getBoolean("preserve-ominous", true);
        long remaining = spawner.cooldownRemaining();
        var data = (org.bukkit.block.data.type.TrialSpawner) block.getBlockData();
        data.setOminous(ominous);
        data.setTrialSpawnerState(spawner.phase() != null ? spawner.phase() : remaining > 0
                ? org.bukkit.block.data.type.TrialSpawner.State.COOLDOWN
                : org.bukkit.block.data.type.TrialSpawner.State.INACTIVE);

        TrialSpawner state = (TrialSpawner) (spawner.state() == null ? block.getState()
                : spawner.state().copy(block.getLocation()));
        state.setBlockData(data);
        state.setOminous(ominous);
        state.setCooldownLength(spawner.cooldownLength());
        state.setCooldownEnd(remaining > 0 ? block.getWorld().getGameTime() + remaining : 0L);
        state.setNextSpawnAttempt(0L);

        TrialMobs.Plan plan = null;
        if (TrialProgress.available()) {
            TrialProgress progress = TrialProgress.of(state);
            plan = mobs.plan(spawner.id(), progress.mobs(), block);
            progress.mobs().retainAll(plan.nearby());
            progress.spawned(Math.max(0, progress.spawned() - plan.leftBehind().size()));
            if (progress.spawned() > 0) {
                state.setNextSpawnAttempt(block.getWorld().getGameTime()
                        + (ominous ? state.getOminousConfiguration() : state.getNormalConfiguration()).getDelay());
            }
        }
        if (!state.update(true, false)) {
            throw new IllegalStateException("The server rejected the block update");
        }
        if (!(block.getState() instanceof TrialSpawner live) || live.isOminous() != ominous
                || live.getCooldownEnd() != state.getCooldownEnd() || !SpawnerItems.sameSpawner(state, live)) {
            throw new IllegalStateException("The placed block does not match the item");
        }
        if (plan != null) {
            mobs.commit(plan);
        }
    }

    private SpawnerItems.Spawner resolve(ItemStack item) {
        SpawnerItems.Spawner carried = SpawnerItems.read(item);
        SpawnerBackups.Backup backup = backups.load(carried.id());
        if (backup != null) {
            try {
                SpawnerItems.Spawner saved = SpawnerItems.read(backup.stack());
                if (saved != null && !saved.damaged()) {
                    return saved;
                }
            } catch (RuntimeException error) {
                plugin.log().error("Could not read the backup of trial spawner " + carried.id() + "; using the item.", error);
            }
        }
        return carried;
    }

    void scanLoaded() {
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            scan(player.getInventory(), true);
            scan(player.getEnderChest(), true);
        }
        for (World world : plugin.getServer().getWorlds()) {
            mobs.removeReturned(world.getEntities());
            for (Chunk chunk : world.getLoadedChunks()) {
                scan(chunk);
                for (Entity entity : chunk.getEntities()) {
                    scan(entity);
                }
            }
        }
    }

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent event) {
        scan(event.getPlayer().getInventory(), true);
        scan(event.getPlayer().getEnderChest(), true);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onInventoryOpen(InventoryOpenEvent event) {
        scan(event.getInventory(), true);
    }

    @EventHandler
    public void onChunkLoad(ChunkLoadEvent event) {
        if (!event.isNewChunk()) {
            scan(event.getChunk());
        }
    }

    @EventHandler
    public void onEntitiesLoad(EntitiesLoadEvent event) {
        event.getEntities().forEach(this::scan);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onItemSpawn(ItemSpawnEvent event) {
        scan(event.getEntity());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onItemPickup(EntityPickupItemEvent event) {
        scan(event.getItem());
    }

    private void scan(Chunk chunk) {
        for (BlockState state : chunk.getTileEntities(block -> true, false)) {
            if (state instanceof Container container && !(state instanceof Lootable loot && loot.hasLootTable())) {
                scan(container instanceof Chest chest ? chest.getBlockInventory() : container.getInventory(), false);
            }
        }
    }

    private void scan(Entity entity) {
        if (entity instanceof Item item) {
            ItemStack replacement = check(item.getItemStack());
            if (replacement != null) {
                item.setItemStack(replacement);
            }
        } else if (entity instanceof InventoryHolder holder && !(entity instanceof Lootable loot && loot.hasLootTable())) {
            scan(holder.getInventory(), false);
        }
    }

    private void scan(Inventory inventory, boolean nested) {
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            ItemStack item = inventory.getItem(slot);
            if (item == null || item.isEmpty()) {
                continue;
            }
            if (nested) {
                backUpContents(item, 0);
            }
            ItemStack replacement = check(item);
            if (replacement != null) {
                inventory.setItem(slot, replacement);
            }
        }
    }

    private void backUpContents(ItemStack item, int depth) {
        if (depth > 4 || !item.hasItemMeta()) {
            return;
        }
        Iterable<ItemStack> contents;
        if (Tag.SHULKER_BOXES.isTagged(item.getType()) && item.getItemMeta() instanceof BlockStateMeta meta
                && meta.hasBlockState() && meta.getBlockState() instanceof Container box) {
            contents = box.getInventory();
        } else if (Tag.ITEMS_BUNDLES.isTagged(item.getType()) && item.getItemMeta() instanceof BundleMeta meta) {
            contents = meta.getItems();
        } else {
            return;
        }
        for (ItemStack content : contents) {
            if (content != null) {
                backUp(content);
                backUpContents(content, depth + 1);
            }
        }
    }

    private ItemStack check(ItemStack item) {
        if (!SpawnerItems.isManaged(item)) {
            return null;
        }
        try {
            backUp(item);
            ItemStack upgraded = SpawnerItems.upgrade(item);
            if (upgraded != null) {
                backUp(upgraded);
            }
            if (upgraded == null && SpawnerItems.read(item).damaged()) {
                SpawnerBackups.Backup backup = backups.load(SpawnerItems.id(item));
                if (backup != null) {
                    plugin.log().info("Repaired damaged trial spawner item " + backup.id() + " from its backup.");
                    return backup.stack().asQuantity(item.getAmount());
                }
            }
            return upgraded;
        } catch (RuntimeException error) {
            plugin.log().warn("Could not check a trial spawner item; it was left unchanged.", error);
            return null;
        }
    }

    private void backUp(ItemStack item) {
        if (!SpawnerItems.isManaged(item)) {
            return;
        }
        UUID id = SpawnerItems.id(item);
        if (id == null || backups.contains(id)) {
            return;
        }
        SpawnerItems.Spawner spawner = SpawnerItems.read(item);
        if (!spawner.damaged()) {
            backups.saveLater(SpawnerBackups.of(id, item, spawner, "Existing item"));
        }
    }

    private static void tell(Player player, String message) {
        player.sendMessage(Component.text("[Mineable Spawners] ", NamedTextColor.DARK_PURPLE)
                .append(Component.text(message, NamedTextColor.GRAY)));
    }
}
