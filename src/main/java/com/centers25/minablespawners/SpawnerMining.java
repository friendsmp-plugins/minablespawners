package com.centers25.minablespawners;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.type.TrialSpawner;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockDamageAbortEvent;
import org.bukkit.event.block.BlockDamageEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scheduler.BukkitTask;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

final class SpawnerMining implements Listener {
    private static final BlockData OBSIDIAN = Material.OBSIDIAN.createBlockData();

    private record Session(BukkitTask task, Location location) {
    }

    private final TrialMinerPlugin plugin;
    private final Map<UUID, Session> sessions = new HashMap<>();

    SpawnerMining(TrialMinerPlugin plugin) {
        this.plugin = plugin;
    }

    boolean isMining(Player player) {
        return sessions.containsKey(player.getUniqueId());
    }

    boolean mayMine(Player player) {
        if (plugin.getConfig().getBoolean("require-permission", true)
                && !player.hasPermission("mineablespawners.mine")) {
            return false;
        }
        return !plugin.getConfig().getBoolean("require-silk-touch", true)
                || player.getInventory().getItemInMainHand().containsEnchantment(Enchantment.SILK_TOUCH);
    }

    boolean isMineable(Block block) {
        if (!(block.getBlockData() instanceof TrialSpawner data)) {
            return false;
        }
        return switch (data.getTrialSpawnerState()) {
            case INACTIVE, COOLDOWN -> true;
            case WAITING_FOR_PLAYERS, ACTIVE ->
                    TrialProgress.available() && plugin.getConfig().getBoolean("mine-active", true);
            case WAITING_FOR_REWARD_EJECTION, EJECTING_REWARD -> false;
        };
    }

    static void sendRefusal(Player player, Block block) {
        boolean rewarding = block.getBlockData() instanceof TrialSpawner data
                && (data.getTrialSpawnerState() == TrialSpawner.State.WAITING_FOR_REWARD_EJECTION
                || data.getTrialSpawnerState() == TrialSpawner.State.EJECTING_REWARD);
        player.sendMessage(Component.text("[Mineable Spawners] ", NamedTextColor.DARK_PURPLE)
                .append(Component.text(rewarding
                        ? "This spawner is handing out its rewards. Try again in a moment."
                        : "This spawner cannot be mined while its trial is active.", NamedTextColor.GRAY)));
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDamage(BlockDamageEvent event) {
        Block block = event.getBlock();
        Player player = event.getPlayer();
        if (block.getType() != Material.TRIAL_SPAWNER) {
            return;
        }
        stop(player);
        if (!mayMine(player)) {
            event.setCancelled(true);
            return;
        }
        if (!isMineable(block)) {
            event.setCancelled(true);
            sendRefusal(player, block);
            return;
        }
        if (player.getGameMode() != GameMode.SURVIVAL) {
            return;
        }
        ItemStack tool = player.getInventory().getItemInMainHand().clone();
        BukkitTask task = new BukkitRunnable() {
            private float progress;
            private int lastStage = -1;

            @Override
            public void run() {
                if (!player.isOnline() || player.getGameMode() != GameMode.SURVIVAL
                        || block.getType() != Material.TRIAL_SPAWNER
                        || !block.equals(player.getTargetBlockExact(6))
                        || !tool.equals(player.getInventory().getItemInMainHand())
                        || !mayMine(player) || !isMineable(block)) {
                    stop(player);
                    return;
                }
                progress += speed(player, block, tool);
                if (progress >= 1f) {
                    stop(player);
                    player.breakBlock(block);
                    return;
                }
                int stage = Math.min(9, (int) (progress * 10f));
                if (stage != lastStage) {
                    player.sendBlockDamage(block.getLocation(), Math.min(1f, (stage + 0.5f) / 9f), -player.getEntityId());
                    lastStage = stage;
                }
            }
        }.runTaskTimer(plugin, 1L, 1L);
        sessions.put(player.getUniqueId(), new Session(task, block.getLocation()));
    }

    @EventHandler
    public void onDamageAbort(BlockDamageAbortEvent event) {
        Session session = sessions.get(event.getPlayer().getUniqueId());
        if (session != null && session.location().equals(event.getBlock().getLocation())) {
            stop(event.getPlayer());
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        stop(event.getPlayer());
    }

    void stop(Player player) {
        Session session = sessions.remove(player.getUniqueId());
        if (session != null) {
            session.task().cancel();
            player.sendBlockDamage(session.location(), 0f, -player.getEntityId());
        }
    }

    void stopAll() {
        for (UUID id : List.copyOf(sessions.keySet())) {
            Player player = plugin.getServer().getPlayer(id);
            if (player != null) {
                stop(player);
            }
        }
    }

    private static float speed(Player player, Block block, ItemStack tool) {
        BlockData spawner = block.getBlockData();
        float spawnerDivisor = !spawner.requiresCorrectToolForDrops() || spawner.isPreferredTool(tool) ? 30f : 100f;
        float obsidianDivisor = OBSIDIAN.isPreferredTool(tool) ? 30f : 100f;
        return block.getBreakSpeed(player)
                * OBSIDIAN.getDestroySpeed(tool, true) / spawner.getDestroySpeed(tool, true)
                * spawnerDivisor / obsidianDivisor;
    }
}
