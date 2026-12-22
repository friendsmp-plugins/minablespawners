package com.centers25.minablespawners;

import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;
import java.util.zip.CRC32;

final class SpawnerBackups implements AutoCloseable {
    private static final int MAGIC = 0x4D535042;
    private static final int FORMAT = 1;
    private static final int MAX_SIZE = 16 * 1024 * 1024;
    private static final String RECORD = ".spawner";
    private static final String PLACED = ".placed";

    record Backup(UUID id, long time, String origin, String mob, boolean ominous, byte[] item) {
        ItemStack stack() {
            return ItemStack.deserializeBytes(item);
        }
    }

    private final TrialMinerPlugin plugin;
    private final Path directory;
    private final Set<UUID> known = ConcurrentHashMap.newKeySet();
    private final Map<UUID, Backup> unwritten = new ConcurrentHashMap<>();
    private final ExecutorService writer = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().name("minablespawners-backups").daemon().factory());

    SpawnerBackups(TrialMinerPlugin plugin) throws IOException {
        this.plugin = plugin;
        directory = plugin.getDataFolder().toPath().resolve("spawners");
        Files.createDirectories(directory);
        try (Stream<Path> files = Files.list(directory)) {
            files.map(path -> path.getFileName().toString()).filter(name -> name.endsWith(RECORD)).forEach(name -> {
                try {
                    known.add(UUID.fromString(name.substring(0, name.length() - RECORD.length())));
                } catch (IllegalArgumentException ignored) {
                }
            });
        }
    }

    int size() {
        return known.size();
    }

    boolean contains(UUID id) {
        return known.contains(id);
    }

    static Backup of(UUID id, ItemStack item, SpawnerItems.Spawner spawner, String origin) {
        return new Backup(id, System.currentTimeMillis(), origin,
                SpawnerItems.mobName(spawner.state(), spawner.ominous()), spawner.ominous(),
                item.asQuantity(1).serializeAsBytes());
    }

    static String origin(Player player, Location location) {
        return player.getName() + " (" + player.getUniqueId() + ") mined at " + TrialMinerPlugin.describe(location);
    }

    void saveNow(Backup backup) throws IOException {
        write(backup.id() + RECORD, encode(backup));
        known.add(backup.id());
    }

    void saveLater(Backup backup) {
        if (!known.add(backup.id())) {
            return;
        }
        unwritten.put(backup.id(), backup);
        writer.execute(() -> {
            try {
                write(backup.id() + RECORD, encode(backup));
            } catch (IOException error) {
                known.remove(backup.id());
                plugin.log().error("Could not back up trial spawner " + backup.id() + ".", error);
            } finally {
                unwritten.remove(backup.id());
            }
        });
    }

    Backup load(UUID id) {
        if (id == null || !known.contains(id)) {
            return null;
        }
        Backup pending = unwritten.get(id);
        if (pending != null) {
            return pending;
        }
        Path file = directory.resolve(id + RECORD);
        try {
            return decode(id, Files.readAllBytes(file));
        } catch (NoSuchFileException error) {
            known.remove(id);
            return null;
        } catch (IOException | RuntimeException error) {
            plugin.log().error("Backup of trial spawner " + id + " is unreadable; keeping it as .corrupt.", error);
            known.remove(id);
            try {
                Files.move(file, directory.resolve(id + RECORD + ".corrupt"), StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException moveError) {
                plugin.log().warn("Could not set aside the unreadable backup of " + id + ".", moveError);
            }
            return null;
        }
    }

    void discard(UUID id) {
        known.remove(id);
        writer.execute(() -> delete(id));
    }

    void markPlaced(UUID id, String details) {
        if (id == null || !known.contains(id)) {
            return;
        }
        byte[] line = (Instant.now() + " " + details + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8);
        writer.execute(() -> {
            try {
                write(id + PLACED, line);
            } catch (IOException error) {
                plugin.log().warn("Could not record the placement of trial spawner " + id + ".", error);
            }
        });
    }

    void markUnplaced(UUID id) {
        writer.execute(() -> {
            try {
                Files.deleteIfExists(directory.resolve(id + PLACED));
            } catch (IOException error) {
                plugin.log().warn("Could not clear the placement of trial spawner " + id + ".", error);
            }
        });
    }

    String placement(UUID id) {
        try {
            return Files.readString(directory.resolve(id + PLACED)).strip();
        } catch (IOException error) {
            return null;
        }
    }

    List<Backup> newest(String filter, int limit) {
        List<Backup> all = new ArrayList<>();
        for (UUID id : known) {
            try {
                Backup pending = unwritten.get(id);
                Backup backup = pending != null ? pending : decode(id, Files.readAllBytes(directory.resolve(id + RECORD)));
                if (filter == null || backup.origin().toLowerCase().contains(filter.toLowerCase())
                        || backup.mob().equalsIgnoreCase(filter)) {
                    all.add(backup);
                }
            } catch (IOException | RuntimeException ignored) {
            }
        }
        all.sort(Comparator.comparingLong(Backup::time).reversed());
        return List.copyOf(all.subList(0, Math.min(limit, all.size())));
    }

    void prune(int days) {
        if (days <= 0) {
            return;
        }
        writer.execute(() -> {
            Instant cutoff = Instant.now().minus(Duration.ofDays(days));
            try (Stream<Path> files = Files.list(directory)) {
                for (Path file : files.filter(path -> path.toString().endsWith(PLACED)).toList()) {
                    if (Files.getLastModifiedTime(file).toInstant().isBefore(cutoff)) {
                        String name = file.getFileName().toString();
                        UUID id = UUID.fromString(name.substring(0, name.length() - PLACED.length()));
                        known.remove(id);
                        delete(id);
                    }
                }
            } catch (IOException | RuntimeException error) {
                plugin.log().warn("Could not prune old spawner backups.", error);
            }
        });
    }

    @Override
    public void close() {
        writer.shutdown();
        try {
            if (!writer.awaitTermination(30, TimeUnit.SECONDS)) {
                plugin.log().error("Timed out while writing spawner backups.");
            }
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
        }
    }

    void writeNow(Path file, byte[] content) throws IOException {
        try {
            writer.submit(() -> {
                write(file, content);
                return null;
            }).get(15, TimeUnit.SECONDS);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while writing " + file, error);
        } catch (ExecutionException | TimeoutException error) {
            throw new IOException("Could not write " + file, error);
        }
    }

    void writeLater(Path file, byte[] content) {
        writer.execute(() -> {
            try {
                write(file, content);
            } catch (IOException error) {
                plugin.log().error("Could not write " + file + ".", error);
            }
        });
    }

    private void delete(UUID id) {
        try {
            Files.deleteIfExists(directory.resolve(id + RECORD));
            Files.deleteIfExists(directory.resolve(id + PLACED));
        } catch (IOException error) {
            plugin.log().warn("Could not delete the backup of trial spawner " + id + ".", error);
        }
    }

    private void write(String name, byte[] content) throws IOException {
        write(directory.resolve(name), content);
    }

    private static void write(Path file, byte[] content) throws IOException {
        Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
        try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
            ByteBuffer buffer = ByteBuffer.wrap(content);
            while (buffer.hasRemaining()) {
                channel.write(buffer);
            }
            channel.force(true);
        }
        Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    private static byte[] encode(Backup backup) throws IOException {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(body)) {
            out.writeLong(backup.id().getMostSignificantBits());
            out.writeLong(backup.id().getLeastSignificantBits());
            out.writeLong(backup.time());
            out.writeUTF(backup.origin());
            out.writeUTF(backup.mob());
            out.writeBoolean(backup.ominous());
            out.writeInt(backup.item().length);
            out.write(backup.item());
        }
        CRC32 checksum = new CRC32();
        checksum.update(body.toByteArray());
        ByteArrayOutputStream file = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(file)) {
            out.writeInt(MAGIC);
            out.writeInt(FORMAT);
            out.writeLong(checksum.getValue());
            out.write(body.toByteArray());
        }
        return file.toByteArray();
    }

    private static Backup decode(UUID id, byte[] file) throws IOException {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(file))) {
            if (in.readInt() != MAGIC || in.readInt() != FORMAT) {
                throw new IOException("Unknown backup format");
            }
            long expected = in.readLong();
            CRC32 checksum = new CRC32();
            checksum.update(file, 16, file.length - 16);
            if (checksum.getValue() != expected) {
                throw new IOException("Checksum mismatch");
            }
            if (!new UUID(in.readLong(), in.readLong()).equals(id)) {
                throw new IOException("Backup belongs to another spawner");
            }
            long time = in.readLong();
            String origin = in.readUTF();
            String mob = in.readUTF();
            boolean ominous = in.readBoolean();
            int length = in.readInt();
            if (length <= 0 || length > MAX_SIZE) {
                throw new IOException("Invalid item length " + length);
            }
            return new Backup(id, time, origin, mob, ominous, in.readNBytes(length));
        }
    }
}
