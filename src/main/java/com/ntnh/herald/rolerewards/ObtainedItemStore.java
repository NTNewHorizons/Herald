package com.ntnh.herald.rolerewards;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/** Thread-safe TSV persistence of which tracked items each player has obtained. Entries are never removed. */
public final class ObtainedItemStore {

    private static final String HEADER = "# Herald role-reward obtained items v1: uuid<TAB>itemKey";

    private final Path file;
    private final Map<UUID, Set<String>> obtained = new HashMap<>();

    public ObtainedItemStore(Path file) throws IOException {
        this.file = file;
        load();
    }

    private synchronized void load() throws IOException {
        obtained.clear();
        if (!Files.exists(file)) return;
        int lineNumber = 0;
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            lineNumber++;
            if (line.trim()
                .isEmpty() || line.startsWith("#")) continue;
            String[] fields = line.split("\\t", -1);
            if (fields.length != 2 || fields[1].isEmpty()) {
                throw new IOException("Invalid obtained-item entry at line " + lineNumber);
            }
            try {
                obtained.computeIfAbsent(UUID.fromString(fields[0]), ignored -> new TreeSet<>())
                    .add(fields[1]);
            } catch (IllegalArgumentException e) {
                throw new IOException("Invalid obtained-item entry at line " + lineNumber, e);
            }
        }
    }

    public synchronized boolean has(UUID uuid, String key) {
        Set<String> keys = obtained.get(uuid);
        return keys != null && keys.contains(key);
    }

    public synchronized boolean hasAll(UUID uuid, Collection<String> keys) {
        Set<String> owned = obtained.get(uuid);
        return keys.isEmpty() || owned != null && owned.containsAll(keys);
    }

    public synchronized Set<String> get(UUID uuid) {
        Set<String> keys = obtained.get(uuid);
        return keys == null ? Collections.emptySet() : Collections.unmodifiableSet(new TreeSet<>(keys));
    }

    /** Records keys and saves once. Returns true when at least one key was new. */
    public synchronized boolean record(UUID uuid, Collection<String> keys) throws IOException {
        Set<String> owned = obtained.computeIfAbsent(uuid, ignored -> new TreeSet<>());
        List<String> added = new ArrayList<>();
        for (String key : keys) if (owned.add(key)) added.add(key);
        if (added.isEmpty()) return false;
        try {
            saveLocked();
        } catch (IOException e) {
            owned.removeAll(added);
            if (owned.isEmpty()) obtained.remove(uuid);
            throw e;
        }
        return true;
    }

    private void saveLocked() throws IOException {
        Path parent = file.toAbsolutePath()
            .getParent();
        if (parent != null) Files.createDirectories(parent);
        Path temporary = Files.createTempFile(parent, "role-rewards-obtained-", ".tmp");
        boolean moved = false;
        try {
            List<UUID> uuids = new ArrayList<>(obtained.keySet());
            uuids.sort(null);
            try (BufferedWriter writer = Files
                .newBufferedWriter(temporary, StandardCharsets.UTF_8, StandardOpenOption.TRUNCATE_EXISTING)) {
                writer.write(HEADER);
                writer.newLine();
                for (UUID uuid : uuids) {
                    for (String key : obtained.get(uuid)) {
                        writer.write(uuid.toString());
                        writer.write('\t');
                        writer.write(key);
                        writer.newLine();
                    }
                }
            }
            try {
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
            moved = true;
        } finally {
            if (!moved) Files.deleteIfExists(temporary);
        }
    }
}
