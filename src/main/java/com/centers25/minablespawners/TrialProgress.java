package com.centers25.minablespawners;

import org.bukkit.Material;
import org.bukkit.block.BlockState;
import org.bukkit.block.TrialSpawner;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Set;
import java.util.UUID;

final class TrialProgress {
    private static final Boolean AVAILABLE = probe();

    private final Object data;

    private TrialProgress(Object data) {
        this.data = data;
    }

    static boolean available() {
        return AVAILABLE;
    }

    static TrialProgress of(TrialSpawner snapshot) {
        try {
            Object entity = null;
            for (Class<?> type = snapshot.getClass(); type != null && entity == null; type = type.getSuperclass()) {
                for (Method method : type.getDeclaredMethods()) {
                    if (method.getName().equals("getSnapshot") && method.getParameterCount() == 0) {
                        method.setAccessible(true);
                        entity = method.invoke(snapshot);
                        break;
                    }
                }
            }
            if (entity == null) {
                throw new NoSuchMethodException("getSnapshot");
            }
            Object spawner = entity.getClass().getMethod("getTrialSpawner").invoke(entity);
            return new TrialProgress(spawner.getClass().getMethod("getStateData").invoke(spawner));
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("Trial progress is not accessible on this server version", error);
        }
    }

    int spawned() {
        try {
            return field("totalMobsSpawned").getInt(data);
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException(error);
        }
    }

    void spawned(int value) {
        try {
            field("totalMobsSpawned").setInt(data, value);
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException(error);
        }
    }

    @SuppressWarnings("unchecked")
    Set<UUID> mobs() {
        try {
            return (Set<UUID>) field("currentMobs").get(data);
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException(error);
        }
    }

    private Field field(String name) throws NoSuchFieldException {
        Field field = data.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static boolean probe() {
        try {
            BlockState state = ((BlockStateMeta) new ItemStack(Material.TRIAL_SPAWNER).getItemMeta()).getBlockState();
            TrialProgress progress = of((TrialSpawner) state);
            progress.spawned(3);
            progress.mobs().add(new UUID(0L, 1L));
            return progress.spawned() == 3 && progress.mobs().size() == 1;
        } catch (RuntimeException error) {
            return false;
        }
    }
}
