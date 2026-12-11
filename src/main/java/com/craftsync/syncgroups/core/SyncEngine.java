package com.craftsync.syncgroups.core;

import com.craftsync.syncgroups.integration.ModSyncSpec;
import com.craftsync.syncgroups.integration.PathsConfig;
import com.craftsync.syncgroups.integration.SyncMode;
import com.google.gson.Gson;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/** Pull, publish and detach mod storage. No Minecraft or loader APIs here. */
public final class SyncEngine {
    private static final String MARKER_PREFIX = ".active_";
    private static final Gson GSON = new Gson();
    private final Object fsLock = new Object();

    public final Path gameDir;
    public final Path rootDir;
    private final PathsConfig config;
    private final Predicate<String> modInstalled;
    private final Predicate<String> redirectAvailable;

    public SyncEngine(Path gameDir, Path rootDir, PathsConfig config, Predicate<String> modInstalled) {
        this(gameDir, rootDir, config, modInstalled, modInstalled);
    }

    public SyncEngine(Path gameDir, Path rootDir, PathsConfig config, Predicate<String> modInstalled,
                      Predicate<String> redirectAvailable) {
        this.gameDir = gameDir.toAbsolutePath().normalize();
        this.rootDir = rootDir.toAbsolutePath().normalize();
        this.config = config;
        this.modInstalled = modInstalled;
        this.redirectAvailable = redirectAvailable;
    }

    public Group createGroup(String tag, int color, List<String> addresses, Map<String, String> names,
                             GroupsStore store) throws IOException {
        Group group = new Group();
        group.id = UUID.randomUUID().toString().substring(0, 8);
        group.tag = tag;
        group.color = String.format("#%06X", color & 0xFFFFFF);
        group.createdAt = Instant.now().getEpochSecond();
        for (String address : addresses) {
            String key = ServerKey.normalize(address);
            if (!key.isEmpty() && !group.contains(key)) {
                group.servers.add(key);
                group.rememberAddress(key, address);
                group.rememberName(key, names == null ? null : names.get(key));
            }
        }
        synchronized (fsLock) {
            store.add(group);
            try {
                if (config.activeMode() != SyncMode.REDIRECT) {
                    for (String key : group.servers) {
                        pullCopies(group, StorageIdentity.remembered(group, key));
                    }
                }
            } catch (IOException | RuntimeException e) {
                try {
                    dissolveGroup(group, store);
                } catch (IOException rollback) {
                    e.addSuppressed(rollback);
                }
                throw e;
            }
            return group;
        }
    }

    /** Resolve membership under the same lock used by removal and dissolution. */
    Join prepareJoin(GroupsStore store, StorageIdentity joined) throws IOException {
        synchronized (fsLock) {
            Group group = store.byServer(joined.key()).orElse(null);
            if (group == null) {
                Diag.info("JOIN: no group for %s", joined.key());
                return null;
            }
            // Remember the address and name of the actual connection, not the redirect target.
            store.rememberServer(group.id, joined.key(), joined.address(), joined.name());
            group = store.byId(group.id).orElseThrow();
            Diag.info("JOIN: '%s' (%s) in group '%s', mode=%s", joined.name(), joined.key(), group.tag,
                    config.activeMode().id());
            if (!recoverDirtyMarkersLocked(group)) {
                throw new IOException("Crash recovery incomplete for group " + group.tag);
            }
            reconcileLinks(group, config.symlinkMode());
            if (config.activeMode() == SyncMode.REDIRECT) {
                StorageIdentity canonical = StorageIdentity.remembered(group, group.servers.getFirst());
                return new Join(group, joined, prepareRedirect(group, canonical));
            }
            restoreRedirectSnapshots(group);
            pullCopies(group, joined);
            return new Join(group, joined, Map.of());
        }
    }

    record Join(Group group, StorageIdentity joined, Map<String, StorageIdentity> redirects) {}

    /** The old snapshot is imported once, not copied back and forth on each redirect join. */
    private Map<String, StorageIdentity> prepareRedirect(Group group, StorageIdentity canonical) throws IOException {
        Map<String, StorageIdentity> redirects = new LinkedHashMap<>();
        for (ModSyncSpec spec : activeSpecs(group)) {
            if (!redirectAvailable.test(spec.modId)) {
                Diag.warn("REDIRECT %s: no verified hook for this version; leaving its folders alone", spec.modId);
                continue;
            }
            Path receipt = modDir(group, spec).resolve(".redirect.json");
            StorageIdentity previous = readIdentity(receipt);
            StorageIdentity target = previous != null && previous.key().equals(canonical.key())
                    ? previous : canonical;
            if (!ServerKey.canUseForStorage(target.address())) {
                Diag.warn("REDIRECT %s: unsafe storage address %s", spec.modId, target.address());
                continue;
            }
            if ("distanthorizons".equals(spec.modId)
                    && (target.name() == null || ModSyncSpec.distantHorizonsFolder(target.name()) == null)) {
                Diag.warn("REDIRECT %s: no canonical server-list name for %s", spec.modId, target.key());
                continue;
            }
            if (!target.equals(previous)) {
                if (previous != null && !publishMod(group, spec, previous, false, false)) {
                    throw new IOException("Could not export previous redirect storage: " + receipt);
                }
                for (ModSyncSpec.Root root : spec.roots) {
                    Path local = root.resolvePrimary(gameDir, target.vars());
                    if (local != null) {
                        pullRoot(group, spec, root, target, local, false, false);
                    }
                }
                writeIdentity(receipt, target);
            }
            Diag.info("REDIRECT %s: storage at %s (%s)", spec.modId, target.address(), target.name());
            redirects.put(spec.modId, target);
        }
        return Map.copyOf(redirects);
    }

    private void restoreRedirectSnapshots(Group group) throws IOException {
        restoreRedirectSnapshots(group, key -> true);
    }

    private void restoreRedirectSnapshots(Group group, Predicate<String> export) throws IOException {
        for (ModSyncSpec spec : activeSpecs(group)) {
            Path receipt = modDir(group, spec).resolve(".redirect.json");
            StorageIdentity previous = readIdentity(receipt);
            if (previous != null && export.test(previous.key())) {
                if (!publishMod(group, spec, previous, false, false)) {
                    throw new IOException("Could not export redirect storage: " + receipt);
                }
                Files.delete(receipt);
            }
        }
    }

    /** Disk-mode entry point used by the filesystem integration checks. */
    public boolean pullForJoin(Group group, String serverKey, String serverName) throws IOException {
        synchronized (fsLock) {
            if (!recoverDirtyMarkersLocked(group)) {
                return false;
            }
            detachOldAliases(group);
            StorageIdentity joined = new StorageIdentity(serverKey, group.addressOf(serverKey), serverName);
            if (config.activeMode() == SyncMode.REDIRECT) {
                prepareRedirect(group, StorageIdentity.remembered(group, group.servers.getFirst()));
            } else {
                restoreRedirectSnapshots(group);
                pullCopies(group, joined);
            }
            return true;
        }
    }

    private void pullCopies(Group group, StorageIdentity joined) throws IOException {
        for (ModSyncSpec spec : activeSpecs(group)) {
            for (ModSyncSpec.Root root : spec.roots) {
                Path local = root.resolvePrimary(gameDir, joined.vars());
                if (local == null) {
                    Diag.warn("PULL %s: unresolved %s for %s", spec.modId, root.path, joined.key());
                    continue;
                }
                pullRoot(group, spec, root, joined, local, linkedMode(root), true);
            }
        }
    }

    private void pullRoot(Group group, ModSyncSpec spec, ModSyncSpec.Root root, StorageIdentity identity,
                          Path local, boolean link, boolean seed) throws IOException {
        Path sync = syncPath(group, spec, root);
        if (DirOps.linksTo(local, sync)) {
            if (link) {
                if (!Files.isDirectory(sync, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IOException("Missing shared storage for " + local);
                }
                return;
            }
            DirOps.detach(local, sync, true);
        }
        if (DirOps.overlaps(local, sync)) {
            throw new IOException("Local and shared storage overlap: " + local + " and " + sync);
        }
        if ("prefix".equals(root.mode)) {
            pullPrefix(group, spec, root, identity, local, sync, seed);
            return;
        }
        requireDirectoryOrAbsent(local);
        requireDirectoryOrAbsent(sync);
        boolean localData = DirOps.existsAndNonEmpty(local);
        if (!DirOps.existsAndNonEmpty(sync) && localData && seed) {
            installCopy(local, sync, null);
        }
        if (link) {
            Files.createDirectories(sync);
            Path backup = localData && !DirOps.sameContent(local, sync) ? backup(group, spec, identity, local) : null;
            new GroupLinks(gameDir, groupDir(group)).record(local, sync);
            DirOps.replaceWithRelativeSymlink(local, sync, backup);
            Diag.info("PULL %s: linked %s -> %s", spec.modId, local, sync);
        } else if (DirOps.existsAndNonEmpty(sync) && !DirOps.sameContent(local, sync)) {
            installCopy(sync, local, localData ? backup(group, spec, identity, local) : null);
            Diag.info("PULL %s: %s -> %s", spec.modId, sync, local);
        }
    }

    private void pullPrefix(Group group, ModSyncSpec spec, ModSyncSpec.Root root, StorageIdentity identity,
                            Path local, Path sync, boolean seed) throws IOException {
        requireDirectoryOrAbsent(sync);
        Map<String, Path> source = prefixSnapshot(group, root, sync);
        List<Path> existing = root.resolveExisting(gameDir, identity.vars());
        for (Path entry : existing) {
            requireDataEntry(entry);
        }
        if (source.isEmpty()) {
            if (seed && !existing.isEmpty()) {
                publishPrefix(group, root, local, existing, sync);
            }
            return;
        }
        for (var entry : source.entrySet()) {
            String prefix = local.getFileName().toString();
            String filename = prefix + entry.getKey();
            if (root.suffix(prefix, filename) == null) {
                throw new IOException("Invalid filename in shared prefix snapshot: " + filename);
            }
            Path target = local.resolveSibling(filename);
            requireDataEntry(target);
            if (!DirOps.sameContent(entry.getValue(), target)) {
                installCopy(entry.getValue(), target, DirOps.exists(target) ? backup(group, spec, identity, target) : null);
            }
        }
        // Local-only files may have been created while that mod was excluded. Keep them in backups.
        for (Path entry : existing) {
            String suffix = root.suffix(local.getFileName().toString(), entry.getFileName().toString());
            if (!source.containsKey(suffix)) {
                DirOps.moveTree(entry, backup(group, spec, identity, entry));
            }
        }
    }

    private Map<String, Path> prefixSnapshot(Group group, ModSyncSpec.Root root, Path sync) throws IOException {
        Map<String, Path> files = new LinkedHashMap<>();
        Path snapshot = sync.resolve(".prefix");
        if (DirOps.exists(snapshot)) {
            requireDirectoryOrAbsent(snapshot);
            for (Path file : list(snapshot)) {
                String filename = file.getFileName().toString();
                if (filename.startsWith("data")) {
                    files.put(filename.substring(4), file);
                }
            }
        } else if (Files.isDirectory(sync)) {
            // Older snapshots stored the full filename, including the source address.
            var keys = new LinkedHashSet<>(group.addresses());
            keys.addAll(group.rawAddresses.keySet()); // Legacy snapshots can belong to removed members.
            List<String> prefixes = keys.stream()
                    .flatMap(key -> java.util.stream.Stream.of(root.resolveName(StorageIdentity.remembered(group, key).vars()),
                            root.legacyName(new StorageIdentity(key, key, group.nameOf(key)).vars())))
                    .filter(Objects::nonNull).distinct().toList();
            for (Path file : list(sync)) {
                String filename = file.getFileName().toString();
                String prefix = prefixes.stream().filter(p -> root.suffix(p, filename) != null)
                        .max(java.util.Comparator.comparingInt(String::length)).orElse(null);
                if (prefix != null) {
                    String suffix = root.suffix(prefix, filename);
                    files.merge(suffix, file, (a, b) -> prefixRank(a, suffix, prefixes) <= prefixRank(b, suffix, prefixes) ? a : b);
                }
            }
        }
        return files;
    }

    private static int prefixRank(Path path, String suffix, List<String> prefixes) {
        String name = path.getFileName().toString();
        return prefixes.indexOf(name.substring(0, name.length() - suffix.length()));
    }

    private void publishPrefix(Group group, ModSyncSpec.Root root, Path local, List<Path> entries, Path sync) throws IOException {
        Files.createDirectories(sync);
        Path target = sync.resolve(".prefix");
        requireDirectoryOrAbsent(target);
        Map<String, Path> files = prefixSnapshot(group, root, sync);
        for (Path entry : entries) {
            String suffix = root.suffix(local.getFileName().toString(), entry.getFileName().toString());
            files.put(suffix, entry);
        }
        Path work = DirOps.scratch(target);
        try {
            Path staged = Files.createDirectory(work.resolve("data"));
            for (var file : files.entrySet()) {
                DirOps.copyTree(file.getValue(), staged.resolve("data" + file.getKey()));
            }
            DirOps.install(staged, target, null);
        } finally {
            DirOps.deleteTree(work);
        }
    }

    /** A prepared connection is not a dirty session until it has entered a world. */
    void markJoined(Join join, GroupsStore store) throws IOException {
        synchronized (fsLock) {
            if (config.activeMode() == SyncMode.REDIRECT) {
                return;
            }
            Group current = currentGroup(join, store);
            if (current == null) {
                return;
            }
            for (ModSyncSpec spec : activeSpecs(current)) {
                if (spec.roots.stream().anyMatch(root -> !linkedMode(root)
                        && root.resolveName(join.joined.vars()) != null)) {
                    writeIdentity(markerPath(current, spec, join.joined.key()), join.joined);
                    Diag.info("JOIN: tracking changes for %s at %s", spec.modId, join.joined.key());
                }
            }
        }
    }

    void push(Join join, GroupsStore store, boolean leaving) throws IOException {
        synchronized (fsLock) {
            Group current = currentGroup(join, store);
            if (current != null) {
                pushLocked(current, join.joined, leaving);
            }
        }
    }

    private Group currentGroup(Join join, GroupsStore store) {
        return store.byServer(join.joined.key()).filter(g -> g.id.equals(join.group.id)).orElse(null);
    }

    public boolean push(Group group, String serverKey, String serverName, boolean leaving) throws IOException {
        synchronized (fsLock) {
            return pushLocked(group, new StorageIdentity(serverKey, group.addressOf(serverKey), serverName), leaving);
        }
    }

    private boolean pushLocked(Group group, StorageIdentity identity, boolean leaving) throws IOException {
        if (config.activeMode() == SyncMode.REDIRECT) {
            return true;
        }
        boolean ok = true;
        for (ModSyncSpec spec : activeSpecs(group)) {
            try {
                boolean saved = publishMod(group, spec, identity, true, true);
                ok &= saved;
                if (saved && leaving) {
                    Files.deleteIfExists(markerPath(group, spec, identity.key()));
                }
            } catch (IOException | RuntimeException e) {
                Diag.error("PUSH: keeping recovery marker for " + spec.modId, e);
                ok = false;
            }
        }
        return ok;
    }

    private boolean publishMod(Group group, ModSyncSpec spec, StorageIdentity identity,
                               boolean respectLinkMode, boolean wait) throws IOException {
        boolean ok = true;
        for (ModSyncSpec.Root root : spec.roots) {
            if (respectLinkMode && linkedMode(root)) {
                continue;
            }
            Path local = root.resolvePrimary(gameDir, identity.vars());
            if (local == null) {
                continue;
            }
            Path sync = syncPath(group, spec, root);
            if (DirOps.linksTo(local, sync)) {
                ok &= Files.isDirectory(sync, LinkOption.NOFOLLOW_LINKS);
                continue;
            }
            if (DirOps.overlaps(local, sync)) {
                throw new IOException("Local and shared storage overlap: " + local + " and " + sync);
            }
            if (!"prefix".equals(root.mode)) {
                requireDirectoryOrAbsent(local);
            }
            List<Path> entries = root.resolveExisting(gameDir, identity.vars());
            boolean valid = true;
            for (Path entry : entries) {
                requireDataEntry(entry);
                if (wait && !"none".equals(spec.closeWait)) {
                    long timeout = Math.max(1, config.storageCloseTimeoutSeconds) * 1000L;
                    boolean quiet = StorageCloseWaiter.awaitQuiescent(entry, timeout, config.pushQuiescenceMs);
                    if (!StorageCloseWaiter.awaitClosed(entry, timeout)) {
                        Diag.warn("PUSH %s: storage still busy at %s", spec.modId, entry);
                        valid = false;
                        break;
                    }
                    if (!quiet) {
                        Diag.warn("PUSH %s: quiescence not confirmed at %s", spec.modId, entry);
                    }
                }
                var suspect = IntegrityChecker.forName(spec.integrity).check(entry);
                if (suspect.isPresent()) {
                    Diag.warn("PUSH %s: leaving local data at %s (%s)", spec.modId, entry, suspect.get());
                    valid = false;
                    break;
                }
            }
            if (!valid) {
                ok = false;
            } else if (!entries.isEmpty()) {
                requireDirectoryOrAbsent(sync);
                if ("prefix".equals(root.mode)) {
                    publishPrefix(group, root, local, entries, sync);
                } else {
                    // Preserve separate dimensions and worlds from earlier sessions.
                    for (Path child : list(local)) {
                        Path shared = sync.resolve(child.getFileName());
                        if (!DirOps.sameContent(child, shared)) {
                            installCopy(child, shared, null);
                        }
                    }
                }
                Diag.info("PUSH %s: %s -> %s", spec.modId, local, sync);
            }
        }
        return ok;
    }

    public boolean recoverDirtyMarkers(Group group) {
        synchronized (fsLock) {
            return recoverDirtyMarkersLocked(group);
        }
    }

    private boolean recoverDirtyMarkersLocked(Group group) {
        boolean ok = true;
        for (ModSyncSpec spec : activeSpecs(group)) {
            Path dir = modDir(group, spec);
            if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
                continue;
            }
            try {
                for (Path marker : list(dir)) {
                    if (!marker.getFileName().toString().startsWith(MARKER_PREFIX)) {
                        continue;
                    }
                    String filename = marker.getFileName().toString();
                    StorageIdentity source = filename.matches("\\.active_[a-f0-9-]{36}\\.json")
                            ? readIdentity(marker) : legacyMarker(group, marker);
                    if (source == null || !group.accepts(source.key())) {
                        continue;
                    }
                    if (spec.roots.stream().noneMatch(root -> root.resolveName(source.vars()) != null)
                            || !publishMod(group, spec, source, false, false)) {
                        ok = false;
                        continue;
                    }
                    Files.delete(marker);
                    Diag.info("RECOVERY %s: recovered working copy for %s", spec.modId, source.key());
                }
            } catch (IOException | RuntimeException e) {
                Diag.error("RECOVERY: keeping markers for " + spec.modId, e);
                ok = false;
            }
        }
        return ok;
    }

    private static StorageIdentity legacyMarker(Group group, Path marker) throws IOException {
        List<String> fields = Files.readAllLines(marker);
        String key;
        if (fields.size() >= 3 && !fields.get(2).isBlank()) {
            key = fields.get(2);
        } else {
            String suffix = marker.getFileName().toString().substring(MARKER_PREFIX.length());
            List<String> matches = group.addresses().stream().filter(k -> ServerKey.sanitize(k).equals(suffix)).toList();
            key = matches.size() == 1 ? matches.getFirst() : null;
        }
        if (key == null || !group.accepts(key)) {
            return null;
        }
        String name = fields.isEmpty() || fields.getFirst().isBlank() ? group.nameOf(key) : fields.getFirst();
        return new StorageIdentity(key, key, name);
    }

    /** Startup reconciliation and a synchronous entry point for disk tests. */
    public String convertMode(Group group) {
        synchronized (fsLock) {
            try {
                return convertModeLocked(group);
            } catch (IOException | RuntimeException e) {
                Diag.error("MODE: could not reconcile " + group.tag, e);
                return "conversion incomplete";
            }
        }
    }

    public String convertMode(String id, GroupsStore store) {
        synchronized (fsLock) {
            return store.byId(id).map(this::convertMode).orElse("group removed");
        }
    }

    private String convertModeLocked(Group group) throws IOException {
        detachOldAliases(group);
        int detached = reconcileLinks(group, config.activeMode() == SyncMode.SYMLINK);
        if (!recoverDirtyMarkersLocked(group)) {
            // Detaching links is safe, but don't replace local copies while recovery is blocked.
            throw new IOException("Crash recovery incomplete for " + group.tag);
        }
        int linked = 0;
        int already = 0;
        int skipped = 0;
        if (config.activeMode() != SyncMode.REDIRECT) {
            restoreRedirectSnapshots(group);
            for (ModSyncSpec spec : activeSpecs(group)) {
                for (ModSyncSpec.Root root : spec.roots) {
                    if (!"dir".equals(root.mode)) {
                        continue;
                    }
                    for (String key : group.addresses()) {
                        StorageIdentity identity = StorageIdentity.remembered(group, key);
                        Path local = root.resolvePrimary(gameDir, identity.vars());
                        if (local == null) {
                            skipped++;
                        } else if (linkedMode(root) && DirOps.exists(local)) {
                            if (DirOps.linksTo(local, syncPath(group, spec, root))) {
                                already++;
                            } else {
                                try {
                                    pullRoot(group, spec, root, identity, local, true, true);
                                    linked++;
                                } catch (IOException e) {
                                    Diag.error("MODE: leaving " + local + " unchanged", e);
                                    skipped++;
                                }
                            }
                        }
                    }
                }
            }
        }
        return (config.activeMode() == SyncMode.SYMLINK
                ? linked + (linked == 1 ? " folder linked" : " folders linked")
                : detached + (detached == 1 ? " folder detached" : " folders detached"))
                + ", " + already + " already correct, " + skipped + " skipped";
    }

    private int reconcileLinks(Group group, boolean keepEnabledLinks) throws IOException {
        Map<Path, Path> keep = new LinkedHashMap<>();
        if (keepEnabledLinks) {
            for (ModSyncSpec spec : activeSpecs(group)) {
                for (ModSyncSpec.Root root : spec.roots) {
                    if (!"dir".equals(root.mode)) {
                        continue;
                    }
                    for (String key : group.addresses()) {
                        Path local = root.resolvePrimary(gameDir, StorageIdentity.remembered(group, key).vars());
                        if (local != null) {
                            keep.put(local, syncPath(group, spec, root));
                        }
                    }
                }
            }
        }
        return new GroupLinks(gameDir, groupDir(group)).detachUnless(keep, config.mods.values());
    }

    private void detachOldAliases(Group group) throws IOException {
        GroupLinks.detachLegacyAliases(gameDir, group, config.mods.values());
    }

    public void editGroup(Group draft, GroupsStore store) throws IOException {
        synchronized (fsLock) {
            Group current = store.byId(draft.id).orElseThrow(() -> new IOException("Group no longer exists"));
            Set<String> requested = new LinkedHashSet<>();
            for (String address : draft.servers) {
                String key = ServerKey.normalize(address);
                if (key.isEmpty() || !requested.add(key)) {
                    throw new IOException("Choose distinct, non-empty server addresses");
                }
            }
            if (requested.isEmpty() || draft.tag == null || draft.tag.isBlank()) {
                throw new IOException("A group needs a name and at least one server");
            }

            Group updated = current.copyOf();
            updated.tag = draft.tag.trim();
            updated.color = draft.color;
            updated.mods = draft.mods == null ? null : new ArrayList<>(draft.mods);
            for (String key : current.addresses()) {
                updated.rawAddresses.putIfAbsent(key, current.addressOf(key));
            }
            // Keep the first retained member canonical, regardless of checkbox click order.
            updated.servers.retainAll(requested);
            for (String key : requested) {
                if (current.contains(key)) {
                    continue;
                }
                if (store.all().stream().anyMatch(other -> other.accepts(key))) {
                    throw new IOException("A selected address already belongs to a group");
                }
                updated.servers.add(key);
                updated.rememberAddress(key, draft.addressOf(key));
                updated.rememberName(key, draft.nameOf(key));
            }
            updated.aliases.entrySet().removeIf(e -> !updated.contains(e.getValue()));
            boolean removedServer = !updated.servers.containsAll(current.servers);
            if (removedServer || !Objects.equals(current.mods, updated.mods)) {
                detachOldAliases(current);
                reconcileLinks(updated, config.symlinkMode());
            }
            if (removedServer) {
                restoreRedirectSnapshots(current, key -> !updated.contains(key));
            }
            // New members and mods are prepared on the next join, not while editing.
            store.update(updated);
            Diag.info("EDIT: group '%s' (%s) now has %d servers", updated.tag, updated.id, updated.servers.size());
        }
    }

    public void dissolveGroup(Group group, GroupsStore store) throws IOException {
        synchronized (fsLock) {
            Group current = store.byId(group.id).orElseThrow(() -> new IOException("Group no longer exists"));
            detachOldAliases(current);
            reconcileLinks(current, false);
            restoreRedirectSnapshots(current);
            Path dir = groupDir(current);
            Path archive = rootDir.resolve("_dissolved").resolve(current.id + "_" + UUID.randomUUID());
            boolean moved = DirOps.exists(dir);
            if (moved) {
                DirOps.moveTree(dir, archive);
            }
            try {
                store.remove(current);
            } catch (IOException e) {
                if (moved) {
                    try {
                        DirOps.moveTree(archive, dir);
                    } catch (IOException rollback) {
                        e.addSuppressed(rollback);
                    }
                }
                throw e;
            }
            Diag.info("DISSOLVE: %s (%s), archive=%s", current.tag, current.id, archive);
        }
    }

    public boolean redirectAvailable(String modId) {
        return redirectAvailable.test(modId);
    }

    public List<ModSyncSpec> activeSpecs() {
        return activeSpecs(null);
    }

    public List<ModSyncSpec> activeSpecs(Group group) {
        return config.mods.values().stream().filter(spec -> modInstalled.test(spec.modId) && !spec.roots.isEmpty()
                && (group == null || group.syncsMod(spec.modId))).toList();
    }

    private boolean linkedMode(ModSyncSpec.Root root) {
        return config.symlinkMode() && "dir".equals(root.mode);
    }

    private Path groupDir(Group group) {
        return rootDir.resolve(group.id);
    }

    private Path modDir(Group group, ModSyncSpec spec) {
        if (!spec.modId.matches("[a-z0-9_-]+")) {
            throw new IllegalArgumentException("Invalid mod id: " + spec.modId);
        }
        return groupDir(group).resolve(spec.modId);
    }

    private Path syncPath(Group group, ModSyncSpec spec, ModSyncSpec.Root root) {
        return modDir(group, spec).resolve(root.syncName());
    }

    private Path backup(Group group, ModSyncSpec spec, StorageIdentity identity, Path entry) {
        Path backup = groupDir(group).resolve("_backups").resolve(ServerKey.sanitize(identity.key()) + "_"
                + Instant.now().getEpochSecond() + "_" + UUID.randomUUID()).resolve(spec.modId).resolve(entry.getFileName());
        Diag.info("BACKUP: %s -> %s", entry, backup);
        return backup;
    }

    private static void installCopy(Path source, Path target, Path backup) throws IOException {
        if (DirOps.overlaps(source, target)) {
            throw new IOException("Refusing to copy overlapping paths: " + source + " and " + target);
        }
        Path work = DirOps.scratch(target);
        try {
            Path staged = work.resolve("data");
            DirOps.copyTree(source, staged);
            DirOps.install(staged, target, backup);
        } finally {
            DirOps.deleteTree(work);
        }
    }

    private static void requireDirectoryOrAbsent(Path path) throws IOException {
        if (!Files.notExists(path, LinkOption.NOFOLLOW_LINKS) && !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Expected a real directory at " + path);
        }
    }

    private static void requireDataEntry(Path path) throws IOException {
        if (!Files.notExists(path, LinkOption.NOFOLLOW_LINKS) && !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)
                && !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Not an ordinary file or directory: " + path);
        }
    }

    private static List<Path> list(Path dir) throws IOException {
        try (var entries = Files.list(dir)) {
            return entries.sorted().toList();
        }
    }

    private Path markerPath(Group group, ModSyncSpec spec, String key) {
        return modDir(group, spec).resolve(MARKER_PREFIX
                + UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)) + ".json");
    }

    private static StorageIdentity readIdentity(Path file) throws IOException {
        if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Expected a regular file at " + file);
        }
        StorageIdentity identity = GSON.fromJson(Files.readString(file), StorageIdentity.class);
        if (identity == null || identity.key() == null || identity.key().isBlank()
                || !identity.key().equals(ServerKey.normalize(identity.address()))) {
            throw new IOException("Invalid storage identity in " + file);
        }
        return identity;
    }

    private static void writeIdentity(Path file, StorageIdentity identity) throws IOException {
        Files.createDirectories(file.getParent());
        Path temp = Files.createTempFile(file.getParent(), ".identity-", ".tmp");
        try {
            Files.writeString(temp, GSON.toJson(identity));
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
