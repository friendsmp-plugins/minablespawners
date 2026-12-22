package com.centers25.minablespawners;

import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.EquipmentSlot;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

final class TrialMobs implements Listener {
    private static final double NEARBY = 16.0;

    record Plan(UUID spawner, Set<UUID> nearby, Set<UUID> leftBehind) {
    }

    private final TrialMinerPlugin plugin;
    private final SpawnerBackups files;
    private final Path file;
    private final Map<UUID, UUID> away = new HashMap<>();
    private final Set<UUID> returned = new HashSet<>();

    TrialMobs(TrialMinerPlugin plugin, SpawnerBackups files) throws IOException {
        this.plugin = plugin;
        this.files = files;
        file = plugin.getDataFolder().toPath().resolve("trial-mobs.txt");
        if (Files.exists(file)) {
            for (String line : Files.readAllLines(file)) {
                String[] parts = line.split(" ");
                try {
                    if (parts[0].equals("away")) {
                        away.put(UUID.fromString(parts[1]), UUID.fromString(parts[2]));
                    } else if (parts[0].equals("returned")) {
                        returned.add(UUID.fromString(parts[1]));
                    }
                } catch (IllegalArgumentException | ArrayIndexOutOfBoundsException error) {
                    plugin.log().warn("Ignored a damaged line in " + file.getFileName() + ".");
                }
            }
        }
    }

    void detach(UUID spawner, Set<UUID> mobs) throws IOException {
        if (mobs.isEmpty()) {
            return;
        }
        for (UUID mob : mobs) {
            if (isAlive(plugin.getServer().getEntity(mob))) {
                away.put(mob, spawner);
            }
        }
        try {
            files.writeNow(file, content());
        } catch (IOException error) {
            away.values().removeIf(spawner::equals);
            throw error;
        }
    }

    void forget(UUID spawner) {
        if (away.values().removeIf(spawner::equals)) {
            save();
        }
    }

    Plan plan(UUID spawner, Set<UUID> mobs, Block block) {
        Set<UUID> nearby = new HashSet<>();
        Set<UUID> leftBehind = new HashSet<>();
        for (UUID mob : mobs) {
            if (returned.contains(mob)) {
                leftBehind.add(mob);
            } else if (spawner != null && spawner.equals(away.get(mob))) {
                Entity entity = plugin.getServer().getEntity(mob);
                if (entity == null) {
                    leftBehind.add(mob);
                } else if (isAlive(entity)) {
                    boolean near = entity.getWorld().equals(block.getWorld())
                            && entity.getLocation().distanceSquared(block.getLocation().toCenterLocation()) <= NEARBY * NEARBY;
                    (near ? nearby : leftBehind).add(mob);
                }
            }
        }
        return new Plan(spawner, nearby, leftBehind);
    }

    void commit(Plan plan) {
        boolean changed = away.values().removeIf(id -> id.equals(plan.spawner()));
        for (UUID mob : plan.leftBehind()) {
            Entity entity = plugin.getServer().getEntity(mob);
            if (entity == null) {
                changed |= returned.add(mob);
            } else {
                changed |= returned.remove(mob);
                remove(entity);
            }
        }
        if (changed) {
            save();
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDeath(EntityDeathEvent event) {
        gone(event.getEntity());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRemove(EntityRemoveEvent event) {
        if (event.getCause() != EntityRemoveEvent.Cause.UNLOAD && event.getCause() != EntityRemoveEvent.Cause.PLAYER_QUIT) {
            gone(event.getEntity());
        }
    }

    @EventHandler
    public void onLoad(EntitiesLoadEvent event) {
        removeReturned(event.getEntities());
    }

    void removeReturned(List<Entity> entities) {
        if (returned.isEmpty()) {
            return;
        }
        boolean changed = false;
        for (Entity entity : entities) {
            if (returned.remove(entity.getUniqueId())) {
                remove(entity);
                changed = true;
            }
        }
        if (changed) {
            save();
        }
    }

    private void gone(Entity entity) {
        if (away.remove(entity.getUniqueId()) != null) {
            save();
        }
    }

    private static boolean isAlive(Entity entity) {
        return entity != null && !entity.isDead() && (!(entity instanceof LivingEntity living) || living.getHealth() > 0);
    }

    private static void remove(Entity entity) {
        if (entity instanceof Mob mob) {
            for (EquipmentSlot slot : EquipmentSlot.values()) {
                if (mob.canUseEquipmentSlot(slot) && !mob.getEquipment().getItem(slot).isEmpty()
                        && mob.getEquipment().getDropChance(slot) >= 1f) {
                    mob.getWorld().dropItem(mob.getLocation(), mob.getEquipment().getItem(slot));
                }
            }
        }
        entity.remove();
    }

    private byte[] content() {
        List<String> lines = new ArrayList<>();
        away.forEach((mob, spawner) -> lines.add("away " + mob + " " + spawner));
        returned.forEach(mob -> lines.add("returned " + mob));
        return (String.join("\n", lines) + "\n").getBytes(StandardCharsets.UTF_8);
    }

    private void save() {
        files.writeLater(file, content());
    }
}
