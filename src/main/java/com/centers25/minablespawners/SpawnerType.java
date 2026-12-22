package com.centers25.minablespawners;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.block.TrialSpawner;
import org.bukkit.block.data.type.TrialSpawner.State;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.UUID;

enum SpawnerType {
    BREEZE("breeze"),
    ZOMBIE("melee/zombie"),
    HUSK("melee/husk"),
    SPIDER("melee/spider"),
    SKELETON("ranged/skeleton"),
    STRAY("ranged/stray"),
    BOGGED("ranged/poison_skeleton"),
    SLOW_SKELETON("slow_ranged/skeleton"),
    SLOW_STRAY("slow_ranged/stray"),
    SLOW_BOGGED("slow_ranged/poison_skeleton"),
    BABY_ZOMBIE("small_melee/baby_zombie"),
    CAVE_SPIDER("small_melee/cave_spider"),
    SILVERFISH("small_melee/silverfish"),
    SLIME("small_melee/slime");

    private final String path;

    SpawnerType(String path) {
        this.path = path;
    }

    String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    static SpawnerType find(String id) {
        for (SpawnerType type : values()) {
            if (type.id().equalsIgnoreCase(id)) {
                return type;
            }
        }
        return null;
    }

    String displayName() {
        StringBuilder name = new StringBuilder();
        for (String word : id().split("_")) {
            name.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1)).append(' ');
        }
        return name.append("Trial Spawner").toString();
    }

    ItemStack create(boolean ominous) {
        String config = "minecraft:trial_chamber/" + path;
        ItemStack vanilla = Bukkit.getItemFactory().createItemStack("minecraft:trial_spawner[block_entity_data={"
                + "id:'minecraft:trial_spawner',normal_config:'" + config + "/normal',ominous_config:'"
                + config + "/ominous'}]");
        TrialSpawner state = (TrialSpawner) ((BlockStateMeta) vanilla.getItemMeta()).getBlockState();
        state.setOminous(ominous);
        if (SpawnerItems.mobName(state, ominous).equals("Unknown")) {
            throw new IllegalStateException("This server has no trial spawner configuration " + config);
        }
        UUID id = UUID.nameUUIDFromBytes(("minablespawners:given/" + id() + "/" + ominous)
                .getBytes(StandardCharsets.UTF_8));
        ItemStack item = SpawnerItems.create(state, State.INACTIVE, id, 0L, SpawnerItems.DEFAULT_COOLDOWN_TICKS);
        item.editMeta(meta -> meta.displayName(Component.text(displayName(), NamedTextColor.LIGHT_PURPLE)
                .decoration(TextDecoration.ITALIC, false)));
        return item;
    }
}
