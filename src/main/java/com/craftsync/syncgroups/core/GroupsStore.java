package com.craftsync.syncgroups.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Reads and writes {@code config/syncgroups/groups.json}.
 * Enforces the "one server = one group" invariant from the spec (§5.4).
 */
public final class GroupsStore {

    private static final Logger LOGGER = LoggerFactory.getLogger("syncgroups/groups");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private static final int FORMAT = 2;

    private static final class Root {
        int format;
        List<Group> groups = new ArrayList<>();
    }

    private final Path file;
    private final Root root = new Root();
    private boolean loadFailed;

    public GroupsStore(Path file) {
        this.file = file;
        load();
    }

    private void load() {
        if (Files.notExists(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try {
            Root parsed = GSON.fromJson(Files.readString(file), Root.class);
            if (parsed == null || parsed.groups == null || parsed.format > FORMAT) {
                throw new IOException("Missing groups list or unsupported file format");
            }
            Set<String> ids = new HashSet<>();
            for (Group group : parsed.groups) {
                if (group == null || group.id == null || !group.id.matches("[a-zA-Z0-9_-]+")
                        || group.id.startsWith("_") || !ids.add(group.id)) {
                    throw new IOException("Invalid or duplicate group ID");
                }
                normalize(group, parsed.format < FORMAT);
            }
            root.groups.addAll(parsed.groups);
        } catch (Exception e) {
            loadFailed = true;
            LOGGER.error("Could not read {}; changes are blocked to preserve the file", file, e);
        }
    }

    private static void normalize(Group group, boolean legacy) {
        Set<String> keys = new LinkedHashSet<>();
        var rawAddresses = group.rawAddresses;
        group.rawAddresses = new LinkedHashMap<>();
        if (rawAddresses != null) {
            rawAddresses.forEach((key, address) -> {
                if (key != null && !key.isEmpty() && key.equals(ServerKey.normalize(address))) {
                    group.rawAddresses.put(key, address);
                }
            });
        }
        if (group.servers != null) {
            for (String address : group.servers) {
                String key = ServerKey.normalize(address);
                if (!key.isEmpty() && keys.add(key)) {
                    group.rawAddresses.computeIfAbsent(key, ignored -> address);
                }
            }
        }
        group.servers = new ArrayList<>(keys);

        var names = new LinkedHashMap<String, String>();
        if (group.names != null) {
            group.names.forEach((key, name) -> {
                if (name != null && !name.isBlank()) {
                    names.putIfAbsent(ServerKey.normalize(key), name);
                }
            });
        }
        group.names = names;

        var aliases = new LinkedHashMap<String, String>();
        if (group.aliases != null) {
            group.aliases.forEach((alias, target) -> {
                String key = ServerKey.normalize(alias);
                String member = ServerKey.normalize(target);
                if (!key.isEmpty() && !keys.contains(key) && keys.contains(member)) {
                    aliases.putIfAbsent(key, member);
                    group.rawAddresses.putIfAbsent(key, alias);
                }
            });
        }
        group.aliases = aliases;
        if (group.mods != null) {
            group.mods.removeIf(id -> id == null || id.isBlank());
            if (legacy && group.mods.isEmpty()) {
                group.mods = null;
            }
        }
        if (group.tag == null || group.tag.isBlank()) {
            group.tag = group.id;
        }
        if (group.color == null || !group.color.matches("#[0-9a-fA-F]{6}")) {
            group.color = "#55FFAA";
        }
    }

    public synchronized void save() throws IOException {
        if (loadFailed) {
            throw new IOException("Fix groups.json and restart before changing groups");
        }
        root.format = FORMAT;
        Files.createDirectories(file.getParent());
        // Temp + move: a truncated groups.json loads as "no groups", which would
        // orphan every config/syncgroups/<gid> tree on disk.
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(tmp, GSON.toJson(root));
        Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }

    public synchronized List<Group> all() {
        return List.copyOf(root.groups);
    }

    public synchronized Optional<Group> byServer(String serverKey) {
        var direct = root.groups.stream().filter(g -> g.contains(serverKey)).limit(2).toList();
        if (!direct.isEmpty()) {
            return direct.size() == 1 ? Optional.of(direct.getFirst()) : Optional.empty();
        }
        Group match = null;
        for (Group group : root.groups) {
            if (group.canonicalOf(serverKey) != null) {
                if (match != null) {
                    return Optional.empty(); // An ambiguous alias must not select a data source.
                }
                match = group;
            }
        }
        return Optional.ofNullable(match);
    }

    public synchronized Optional<Group> byId(String id) {
        return root.groups.stream().filter(g -> id.equals(g.id)).findFirst();
    }

    public synchronized boolean contains(String id) {
        return root.groups.stream().anyMatch(g -> id.equals(g.id));
    }

    public synchronized void add(Group group) throws IOException {
        for (String server : group.addresses()) {
            if (root.groups.stream().anyMatch(existing -> existing.accepts(server))) {
                throw new IllegalStateException("Server " + server + " is already in a group");
            }
        }
        if (contains(group.id) || group.servers.isEmpty()) {
            throw new IOException("Invalid new group: " + group.id);
        }
        root.groups.add(group);
        try {
            save();
        } catch (IOException e) {
            // Keep memory and disk in agreement: a group that only exists in memory
            // makes every retry fail with "server already in group".
            root.groups.remove(group);
            throw e;
        }
    }

    public synchronized void remove(Group group) throws IOException {
        for (int i = 0; i < root.groups.size(); i++) {
            if (!root.groups.get(i).id.equals(group.id)) {
                continue;
            }
            Group previous = root.groups.remove(i);
            try {
                save();
            } catch (IOException e) {
                root.groups.add(i, previous);
                throw e;
            }
            return;
        }
    }

    synchronized void rememberServer(String groupId, String key, String address, String name) throws IOException {
        Group latest = byId(groupId).orElse(null);
        if (latest != null && latest.accepts(key)) {
            Group updated = latest.copyOf();
            boolean changed = updated.rememberAddress(key, address);
            if (updated.rememberName(key, name) || changed) {
                update(updated);
            }
        }
    }

    public synchronized void update(Group group) throws IOException {
        // Accept a detached copy as well as the live object: callers that add a
        // group mid-way (createGroup) then work on a snapshot so a concurrent
        // settings change cannot make them write into an object no longer in the
        // list, silently dropping the change from groups.json.
        int idx = -1;
        for (int i = 0; i < root.groups.size(); i++) {
            if (root.groups.get(i).id.equals(group.id)) {
                idx = i;
                break;
            }
        }
        if (idx < 0) {
            throw new IOException("group " + group.id + " is not in the store");
        }
        Group previous = root.groups.set(idx, group);
        try {
            save();
        } catch (IOException e) {
            root.groups.set(idx, previous);
            throw e;
        }
    }
}
