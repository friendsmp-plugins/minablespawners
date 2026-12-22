package com.centers25.minablespawners;

import io.papermc.paper.persistence.PersistentDataContainerView;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.TrialSpawner;
import org.bukkit.block.data.type.TrialSpawner.State;
import org.bukkit.entity.EntityType;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.spawner.TrialSpawnerConfiguration;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

final class SpawnerItems {
    static final int DEFAULT_COOLDOWN_TICKS = 36000;
    private static final int FORMAT = 3;

    private static final Keys KEYS = new Keys("minablespawners");
    private static final Keys LEGACY_KEYS = new Keys("trialminer");

    private static final NamespacedKey TRIAL_STATE = new NamespacedKey("minablespawners", "spawner_trial_state");

    private record Keys(NamespacedKey id, NamespacedKey remaining, NamespacedKey length,
                        NamespacedKey format, NamespacedKey ominous) {
        Keys(String namespace) {
            this(new NamespacedKey(namespace, "spawner_state_id"),
                    new NamespacedKey(namespace, "spawner_cooldown_remaining"),
                    new NamespacedKey(namespace, "spawner_cooldown_length"),
                    new NamespacedKey(namespace, "item_format_version"),
                    new NamespacedKey(namespace, "spawner_ominous"));
        }
    }

    record Spawner(UUID id, TrialSpawner state, State phase, long cooldownRemaining, int cooldownLength,
                   boolean ominous, boolean damaged) {
    }

    private SpawnerItems() {
    }

    static boolean isManaged(ItemStack item) {
        if (item == null || item.getType() != Material.TRIAL_SPAWNER || !item.hasItemMeta()) {
            return false;
        }
        var data = item.getPersistentDataContainer();
        return keys(data) != null;
    }

    static UUID id(ItemStack item) {
        var data = item.getPersistentDataContainer();
        Keys keys = keys(data);
        return keys == null ? null : uuid(data.get(keys.id, PersistentDataType.STRING));
    }

    static ItemStack create(TrialSpawner state, State phase, UUID id, long cooldownRemaining, int cooldownLength) {
        ItemStack item = new ItemStack(Material.TRIAL_SPAWNER);
        BlockStateMeta meta = (BlockStateMeta) item.getItemMeta();
        meta.setBlockState(state);
        write(meta, id, cooldownRemaining, cooldownLength, state.isOminous());
        meta.getPersistentDataContainer().set(TRIAL_STATE, PersistentDataType.STRING, phase.name());
        label(meta, state, state.isOminous());
        item.setItemMeta(meta);
        return item;
    }

    static Spawner read(ItemStack item) {
        if (!isManaged(item)) {
            return null;
        }
        ItemMeta meta = item.getItemMeta();
        var data = meta.getPersistentDataContainer();
        Keys keys = keys(data);
        Long remaining = data.get(keys.remaining, PersistentDataType.LONG);
        Long length = data.get(keys.length, PersistentDataType.LONG);
        Byte ominous = data.get(keys.ominous, PersistentDataType.BYTE);
        TrialSpawner state = state(meta);
        return new Spawner(uuid(data.get(keys.id, PersistentDataType.STRING)), state,
                phase(data.get(TRIAL_STATE, PersistentDataType.STRING)),
                remaining == null ? 0L : Math.max(0L, remaining),
                length == null || length <= 0 ? DEFAULT_COOLDOWN_TICKS : (int) Math.min(length, Integer.MAX_VALUE),
                ominous != null ? ominous != 0 : labelledOminous(meta),
                state == null && labelledMob(meta));
    }

    static ItemStack upgrade(ItemStack item) {
        if (!isManaged(item)) {
            return null;
        }
        var stored = item.getPersistentDataContainer();
        Keys keys = keys(stored);
        Integer format = stored.get(keys.format, PersistentDataType.INTEGER);
        if (keys == KEYS && format != null && format >= FORMAT && stored.has(KEYS.id, PersistentDataType.STRING)) {
            return null;
        }
        Spawner spawner = read(item);
        if (spawner.damaged()) {
            return null;
        }
        ItemStack upgraded = item.clone();
        ItemMeta meta = upgraded.getItemMeta();
        var data = meta.getPersistentDataContainer();
        for (NamespacedKey key : List.of(LEGACY_KEYS.id, LEGACY_KEYS.remaining, LEGACY_KEYS.length,
                LEGACY_KEYS.format, LEGACY_KEYS.ominous)) {
            data.remove(key);
        }
        write(meta, spawner.id() == null ? UUID.randomUUID() : spawner.id(),
                spawner.cooldownRemaining(), spawner.cooldownLength(), spawner.ominous());
        if (format == null || format < FORMAT) {
            label(meta, spawner.state(), spawner.ominous());
        }
        upgraded.setItemMeta(meta);
        if (!sameSpawner(spawner.state(), read(upgraded).state())) {
            throw new IllegalStateException("Upgrading item " + spawner.id() + " would change its spawner data");
        }
        return upgraded;
    }

    static boolean sameSpawner(TrialSpawner first, TrialSpawner second) {
        if (first == null || second == null) {
            return first == second;
        }
        return timeless(first).equals(timeless(second));
    }

    private static ItemMeta timeless(TrialSpawner state) {
        TrialSpawner copy = (TrialSpawner) state.copy();
        copy.setCooldownEnd(0L);
        copy.setNextSpawnAttempt(0L);
        BlockStateMeta meta = (BlockStateMeta) new ItemStack(Material.TRIAL_SPAWNER).getItemMeta();
        meta.setBlockState(copy);
        meta.displayName(null);
        meta.lore(null);
        var data = meta.getPersistentDataContainer();
        List.copyOf(data.getKeys()).forEach(data::remove);
        return meta;
    }

    static String mobName(TrialSpawner state, boolean ominous) {
        if (state == null) {
            return "Unknown";
        }
        TrialSpawnerConfiguration config = ominous ? state.getOminousConfiguration() : state.getNormalConfiguration();
        EntityType type = config.getSpawnedType();
        if (type == null) {
            return "Unknown";
        }
        StringBuilder name = new StringBuilder();
        for (String part : type.name().toLowerCase(Locale.ROOT).split("_")) {
            if (!name.isEmpty()) {
                name.append(' ');
            }
            name.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
        }
        return name.toString();
    }

    private static Keys keys(PersistentDataContainerView data) {
        for (Keys keys : List.of(KEYS, LEGACY_KEYS)) {
            if (data.has(keys.id, PersistentDataType.STRING)
                    || data.has(keys.remaining, PersistentDataType.LONG)
                    || data.has(keys.length, PersistentDataType.LONG)) {
                return keys;
            }
        }
        return null;
    }

    private static TrialSpawner state(ItemMeta meta) {
        return meta instanceof BlockStateMeta block && block.hasBlockState()
                && block.getBlockState() instanceof TrialSpawner spawner ? spawner : null;
    }

    private static void write(ItemMeta meta, UUID id, long remaining, int length, boolean ominous) {
        var data = meta.getPersistentDataContainer();
        data.set(KEYS.id, PersistentDataType.STRING, id.toString());
        data.set(KEYS.remaining, PersistentDataType.LONG, remaining);
        data.set(KEYS.length, PersistentDataType.LONG, (long) length);
        data.set(KEYS.format, PersistentDataType.INTEGER, FORMAT);
        data.set(KEYS.ominous, PersistentDataType.BYTE, (byte) (ominous ? 1 : 0));
    }

    private static void label(ItemMeta meta, TrialSpawner state, boolean ominous) {
        String mob = mobName(state, ominous);
        meta.displayName(text(mob.equals("Unknown") ? "Trial Spawner" : mob + " Trial Spawner",
                NamedTextColor.LIGHT_PURPLE));
        meta.lore(List.of(
                field("Mob", mob, NamedTextColor.WHITE),
                field("Variant", ominous ? "Ominous" : "Standard",
                        ominous ? NamedTextColor.LIGHT_PURPLE : NamedTextColor.WHITE)));
    }

    private static Component text(String value, NamedTextColor color) {
        return Component.text(value, color).decoration(TextDecoration.ITALIC, false);
    }

    private static Component field(String label, String value, NamedTextColor color) {
        return text("• ", NamedTextColor.DARK_GRAY)
                .append(text(label + ": ", NamedTextColor.GRAY))
                .append(text(value, color));
    }

    private static boolean labelledOminous(ItemMeta meta) {
        return lore(meta).stream().anyMatch(line ->
                (line.contains("Type:") || line.contains("Variant:")) && line.contains("Ominous"));
    }

    private static boolean labelledMob(ItemMeta meta) {
        return lore(meta).stream().anyMatch(line -> line.contains("Mob:") && !line.contains("Unknown"));
    }

    private static List<String> lore(ItemMeta meta) {
        List<Component> lore = meta.lore();
        return lore == null ? List.of()
                : lore.stream().map(PlainTextComponentSerializer.plainText()::serialize).toList();
    }

    private static State phase(String value) {
        try {
            return value == null ? null : State.valueOf(value);
        } catch (IllegalArgumentException error) {
            return null;
        }
    }

    private static UUID uuid(String value) {
        try {
            return value == null ? null : UUID.fromString(value);
        } catch (IllegalArgumentException error) {
            return null;
        }
    }
}
