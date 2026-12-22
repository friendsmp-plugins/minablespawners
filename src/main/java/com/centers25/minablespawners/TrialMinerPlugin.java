package com.centers25.minablespawners;

import com.centers25.core.backup.PluginBackups;
import com.centers25.core.logging.PluginLogger;
import com.centers25.core.logging.PluginLogs;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.TrialSpawner;
import org.bukkit.block.data.BlockData;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.spawner.TrialSpawnerConfiguration;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

public final class TrialMinerPlugin extends JavaPlugin {
    private static final int MAX_GIVEN = 36 * 64;

    private PluginLogger log;
    private SpawnerBackups backups;
    private SpawnerMining mining;
    private TrialSpawnerListener listener;

    @Override
    public void onEnable() {
        log = PluginLogs.get(this);
        saveDefaultConfig();
        TrialMobs mobs;
        try {
            backups = new SpawnerBackups(this);
            mobs = new TrialMobs(this, backups);
        } catch (IOException error) {
            throw new UncheckedIOException("Could not open the spawner backup folder", error);
        }
        backups.prune(getConfig().getInt("backup-retention-days", 90));
        PluginBackups.get(this).register(this);
        mining = new SpawnerMining(this);
        listener = new TrialSpawnerListener(this, backups, mining, mobs);
        getServer().getPluginManager().registerEvents(mining, this);
        getServer().getPluginManager().registerEvents(listener, this);
        getServer().getPluginManager().registerEvents(mobs, this);
        if (!TrialProgress.available()) {
            log.warn("This server version hides trial progress, so running trials cannot be mined.");
        }
        getServer().getScheduler().runTask(this, listener::scanLoaded);
        log.info("Mineable Spawners enabled with " + backups.size() + " spawner backup(s).");
    }

    @Override
    public void onDisable() {
        if (backups == null) {
            return;
        }
        mining.stopAll();
        listener.finishPlacements();
        backups.close();
        try {
            PluginBackups.get(this).unregister(this);
        } catch (IllegalStateException ignored) {
        }
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command,
                             @NotNull String label, @NotNull String[] args) {
        if (!command.getName().equalsIgnoreCase("mineablespawners")) {
            return false;
        }
        if (args.length == 0) {
            if (sender.hasPermission("mineablespawners.admin")) {
                sender.sendMessage("§5[Mineable Spawners] §fCommands");
                sender.sendMessage("§8• §d/mineablespawners reload §7— Reload configuration");
                sender.sendMessage("§8• §d/mineablespawners give <player> <type> [amount] [ominous] §7— Give trial spawners");
                sender.sendMessage("§8• §d/mineablespawners debug §7— View targeted spawner data");
                sender.sendMessage("§8• §d/mineablespawners backups [player|mob] §7— List recent spawner backups");
                sender.sendMessage("§8• §d/mineablespawners restore <id> [player] §7— Recreate a spawner item");
            } else {
                sender.sendMessage("§5[Mineable Spawners] §7Mine trial spawners with Silk Touch.");
            }
            return true;
        }

        switch (args[0].toLowerCase()) {
            case "reload" -> {
                if (!sender.hasPermission("mineablespawners.admin")) {
                    sender.sendMessage("§5[Mineable Spawners] §7Administrator permission is required.");
                    return true;
                }
                reloadConfig();
                sender.sendMessage("§5[Mineable Spawners] §dConfiguration reloaded.");
                return true;
            }
            case "give" -> {
                if (!sender.hasPermission("mineablespawners.admin")) {
                    sender.sendMessage("§5[Mineable Spawners] §7Administrator permission is required.");
                    return true;
                }
                if (args.length > 1 || !(sender instanceof Player player)) {
                    giveType(sender, args);
                    return true;
                }
                give(player, new ItemStack(Material.TRIAL_SPAWNER));
                player.sendMessage("§5[Mineable Spawners] §dTrial spawner added to your inventory.");
                return true;
            }
            case "debug" -> {
                if (!sender.hasPermission("mineablespawners.admin")) {
                    sender.sendMessage("§5[Mineable Spawners] §7Administrator permission is required.");
                    return true;
                }
                dumpSpawner(sender, args);
                return true;
            }
            case "backups", "restore" -> {
                if (!sender.hasPermission("mineablespawners.admin")) {
                    sender.sendMessage("§5[Mineable Spawners] §7Administrator permission is required.");
                    return true;
                }
                if (args[0].equalsIgnoreCase("backups")) {
                    listBackups(sender, args.length > 1 ? args[1] : null);
                } else {
                    restoreBackup(sender, args);
                }
                return true;
            }
            default -> {
                sender.sendMessage("§5[Mineable Spawners] §7Unknown command. Use /mineablespawners for help.");
                return true;
            }
        }
    }

    @Override
    public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command,
                                      @NotNull String label, @NotNull String[] args) {
        if (!sender.hasPermission("mineablespawners.admin")) {
            return List.of();
        }
        if (args.length == 1) {
            return Stream.of("reload", "give", "debug", "backups", "restore")
                    .filter(name -> name.startsWith(args[0].toLowerCase())).toList();
        }
        if (args[0].equalsIgnoreCase("give") && args.length > 2) {
            Stream<String> options = switch (args.length) {
                case 3 -> Stream.of(SpawnerType.values()).map(SpawnerType::id);
                case 4 -> Stream.of("1", "16", "64", "ominous");
                case 5 -> args[3].equalsIgnoreCase("ominous") ? Stream.empty() : Stream.of("ominous");
                default -> Stream.empty();
            };
            return options.filter(name -> name.startsWith(args[args.length - 1].toLowerCase())).toList();
        }
        boolean player = args.length == 2 && args[0].equalsIgnoreCase("give")
                || args.length == 2 && args[0].equalsIgnoreCase("backups")
                || args.length == 3 && args[0].equalsIgnoreCase("restore");
        return player ? null : List.of();
    }

    private void listBackups(CommandSender sender, String filter) {
        getServer().getScheduler().runTaskAsynchronously(this, () -> {
            List<Component> lines = new ArrayList<>();
            for (SpawnerBackups.Backup backup : backups.newest(filter, 10)) {
                String placement = backups.placement(backup.id());
                lines.add(Component.text("• ", NamedTextColor.DARK_GRAY)
                        .append(Component.text(backup.mob() + (backup.ominous() ? " (ominous) " : " "), NamedTextColor.WHITE))
                        .append(Component.text(backup.id().toString(), NamedTextColor.LIGHT_PURPLE)
                                .clickEvent(ClickEvent.suggestCommand("/mineablespawners restore " + backup.id())))
                        .append(Component.text(" " + Instant.ofEpochMilli(backup.time()).truncatedTo(ChronoUnit.SECONDS)
                                + ", " + backup.origin()
                                + (placement == null ? ", not placed" : ", " + placement), NamedTextColor.GRAY)));
            }
            getServer().getScheduler().runTask(this, () -> {
                sender.sendMessage("§5[Mineable Spawners] §f" + backups.size() + " backup(s) stored"
                        + (lines.isEmpty() ? ", none matching." : ", newest first:"));
                lines.forEach(sender::sendMessage);
            });
        });
    }

    private void restoreBackup(CommandSender sender, String[] args) {
        Player target = args.length > 2 ? getServer().getPlayerExact(args[2]) : sender instanceof Player player ? player : null;
        if (args.length < 2 || target == null) {
            sender.sendMessage("§5[Mineable Spawners] §7Usage: /mineablespawners restore <id> [online player]");
            return;
        }
        SpawnerBackups.Backup backup;
        try {
            backup = backups.load(UUID.fromString(args[1]));
        } catch (IllegalArgumentException error) {
            backup = null;
        }
        if (backup == null) {
            sender.sendMessage("§5[Mineable Spawners] §7No readable backup has that id.");
            return;
        }
        give(target, backup.stack());
        backups.markUnplaced(backup.id());
        log.info(sender.getName() + " restored trial spawner " + backup.id() + " to " + target.getName() + ".");
        sender.sendMessage("§5[Mineable Spawners] §dSpawner restored to " + target.getName()
                + ". §7If the original still exists, there are now two.");
    }

    private void giveType(CommandSender sender, String[] args) {
        SpawnerType type = args.length > 2 ? SpawnerType.find(args[2]) : null;
        boolean ominous = args.length > 3 && args[args.length - 1].equalsIgnoreCase("ominous");
        int options = args.length - (ominous ? 1 : 0);
        int amount = 1;
        if (options == 4) {
            try {
                amount = Integer.parseInt(args[3]);
            } catch (NumberFormatException error) {
                amount = 0;
            }
        }
        if (type == null || options > 4 || amount < 1 || amount > MAX_GIVEN) {
            sender.sendMessage("§5[Mineable Spawners] §7Usage: /mineablespawners give <player> <type> [1-" + MAX_GIVEN
                    + "] [ominous]");
            sender.sendMessage("§7Types: §f" + String.join(", ", Stream.of(SpawnerType.values()).map(SpawnerType::id).toList()));
            return;
        }
        List<Player> targets = players(sender, args[1]);
        if (targets.isEmpty()) {
            sender.sendMessage("§5[Mineable Spawners] §7No online player matches " + args[1] + ".");
            return;
        }
        ItemStack item;
        try {
            item = type.create(ominous);
        } catch (RuntimeException error) {
            log.error("Could not create a " + type.id() + " trial spawner.", error);
            sender.sendMessage("§5[Mineable Spawners] §7That spawner could not be created. See the console.");
            return;
        }
        SpawnerItems.Spawner spawner = SpawnerItems.read(item);
        backups.saveLater(SpawnerBackups.of(spawner.id(), item, spawner, "given by command"));
        String given = amount + "x " + (ominous ? "Ominous " : "") + type.displayName();
        for (Player target : targets) {
            give(target, item.asQuantity(amount));
            log.info(sender.getName() + " gave " + given + " to " + target.getName() + ".");
            if (target != sender) {
                target.sendMessage("§5[Mineable Spawners] §dYou received " + given + ".");
            }
        }
        sender.sendMessage("§5[Mineable Spawners] §dGave " + given + " to "
                + (targets.size() == 1 ? targets.getFirst().getName() : targets.size() + " players") + ".");
    }

    private List<Player> players(CommandSender sender, String target) {
        Player exact = getServer().getPlayerExact(target);
        if (exact != null) {
            return List.of(exact);
        }
        try {
            return getServer().selectEntities(sender, target).stream()
                    .filter(Player.class::isInstance).map(Player.class::cast).toList();
        } catch (IllegalArgumentException error) {
            return List.of();
        }
    }

    private void give(Player player, ItemStack item) {
        for (ItemStack rest : player.getInventory().addItem(item).values()) {
            for (int left = rest.getAmount(); left > 0; left -= rest.getMaxStackSize()) {
                player.getWorld().dropItem(player.getLocation(), rest.asQuantity(Math.min(left, rest.getMaxStackSize())));
            }
        }
    }

    static String describe(Location location) {
        return location.getWorld().getName() + " " + location.getBlockX() + ","
                + location.getBlockY() + "," + location.getBlockZ();
    }

    private void dumpSpawner(CommandSender sender, String[] args) {
        Block block = null;
        if (args.length >= 4) {
            try {
                int x = Integer.parseInt(args[1]);
                int y = Integer.parseInt(args[2]);
                int z = Integer.parseInt(args[3]);
                org.bukkit.World world = sender instanceof Player p
                        ? p.getWorld()
                        : getServer().getWorlds().get(0);
                block = world.getBlockAt(x, y, z);
            } catch (NumberFormatException ex) {
                sender.sendMessage("§5[Mineable Spawners] §7Usage: /mineablespawners debug [<x> <y> <z>]");
                return;
            }
        } else if (sender instanceof Player player) {
            block = player.getTargetBlockExact(10);
            if (block == null || block.getType() != Material.TRIAL_SPAWNER) {
                Block below = player.getLocation().getBlock().getRelative(0, -1, 0);
                if (below.getType() == Material.TRIAL_SPAWNER) {
                    block = below;
                }
            }
        } else {
            sender.sendMessage("§5[Mineable Spawners] §7Console usage: /mineablespawners debug <x> <y> <z>");
            return;
        }

        if (block == null || block.getType() != Material.TRIAL_SPAWNER) {
            out(sender, "§5[Mineable Spawners] §7No trial spawner was found at the selected location.");
            return;
        }

        long gameTime = block.getWorld().getGameTime();
        out(sender, "§5[Mineable Spawners] §fDebug information");
        out(sender, "§7Location: §f" + block.getX() + ", " + block.getY() + ", " + block.getZ()
                + " §7(" + block.getWorld().getName() + ")");
        out(sender, "§7World time: §f" + gameTime);

        BlockData data = block.getBlockData();
        if (data instanceof org.bukkit.block.data.type.TrialSpawner sd) {
            out(sender, "§7State: §f" + sd.getTrialSpawnerState()
                    + " §8• §7Ominous data: §f" + sd.isOminous());
        } else {
            out(sender, "§7Block data: §fUnavailable");
        }

        BlockState state = block.getState();
        if (!(state instanceof TrialSpawner live)) {
            out(sender, "§7Block entity: §fUnavailable");
            return;
        }

        out(sender, "§8• §7Ominous: §f" + safe(live::isOminous));
        long cooldownEnd = safeLong(live::getCooldownEnd);
        out(sender, "§8• §7Cooldown end: §f" + cooldownEnd
                + (cooldownEnd > 0 ? " (" + (cooldownEnd - gameTime) + " ticks left)" : ""));
        out(sender, "§8• §7Cooldown length: §f" + safeLong(live::getCooldownLength));
        out(sender, "§8• §7Next spawn attempt: §f" + safeLong(live::getNextSpawnAttempt));
        out(sender, "§8• §7Required player range: §f" + safeLong(live::getRequiredPlayerRange));
        out(sender, "§8• §7Tracked players: §f" + safe(() -> live.getTrackedPlayers().size()));
        out(sender, "§8• §7Tracked entities: §f" + safe(() -> live.getTrackedEntities().size()));

        dumpConfig(sender, "normal", safe(live::getNormalConfiguration));
        dumpConfig(sender, "ominous", safe(live::getOminousConfiguration));
    }

    private void dumpConfig(CommandSender sender, String label, Object cfgObj) {
        if (!(cfgObj instanceof TrialSpawnerConfiguration cfg)) {
            out(sender, "§8[" + title(label) + " configuration] §7Unavailable");
            return;
        }
        out(sender, "§8[" + title(label) + " configuration]");
        out(sender, "§8• §7Spawned type: §f" + safe(() -> cfg.getSpawnedType()));
        out(sender, "§8• §7Spawned entity: §f" + safe(() -> cfg.getSpawnedEntity() != null ? "Set" : "None"));
        out(sender, "§8• §7Potential spawns: §f" + safe(() -> {
            var s = cfg.getPotentialSpawns();
            return s == null ? "None" : String.valueOf(s.size());
        }));
        out(sender, "§8• §7Possible rewards: §f" + safe(() -> {
            var r = cfg.getPossibleRewards();
            return r == null ? "None" : String.valueOf(r.size());
        }));
        out(sender, "§8• §7Base spawns: §f" + safe(cfg::getBaseSpawnsBeforeCooldown));
        out(sender, "§8• §7Simultaneous entities: §f" + safe(cfg::getBaseSimultaneousEntities));
        out(sender, "§8• §7Spawn range: §f" + safe(cfg::getSpawnRange));
    }

    private String title(String value) {
        return Character.toUpperCase(value.charAt(0)) + value.substring(1);
    }

    private void out(CommandSender sender, String msg) {
        sender.sendMessage(msg);
        log.debug(org.bukkit.ChatColor.stripColor(msg));
    }

    private Object safe(java.util.concurrent.Callable<?> getter) {
        try {
            Object v = getter.call();
            return v == null ? "None" : v;
        } catch (Throwable t) {
            return "Unavailable (" + t.getClass().getSimpleName() + ")";
        }
    }

    private long safeLong(java.util.concurrent.Callable<? extends Number> getter) {
        try {
            Number v = getter.call();
            return v == null ? -1L : v.longValue();
        } catch (Throwable t) {
            return -1L;
        }
    }

    PluginLogger log() {
        return log;
    }
}
