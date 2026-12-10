package com.craftsync.syncgroups.core;

import com.craftsync.syncgroups.integration.ModSpecs;
import com.craftsync.syncgroups.integration.ModSyncSpec;
import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Receipts let cleanup find managed links after config or membership changes. */
final class GroupLinks {
    private static final Gson GSON = new Gson();
    private final Path game;
    private final Path directory;
    private final Path file;
    private final List<Link> links;

    private record Link(String local, String target) {
    }

    GroupLinks(Path game, Path directory) throws IOException {
        this.game = game.toAbsolutePath().normalize();
        this.directory = directory.toAbsolutePath().normalize();
        file = this.directory.resolve(".links.json");
        try {
            links = DirOps.exists(file)
                    ? GSON.fromJson(Files.readString(file), new TypeToken<ArrayList<Link>>() { }.getType())
                    : new ArrayList<>();
        } catch (RuntimeException e) {
            throw new IOException("Could not read " + file, e);
        }
        if (links == null || links.stream().anyMatch(link -> link == null || link.local == null || link.target == null)) {
            throw new IOException("Invalid link receipts in " + file);
        }
    }

    void record(Path local, Path target) throws IOException {
        Link link = new Link(game.relativize(local.toAbsolutePath().normalize()).toString(),
                directory.relativize(target.toAbsolutePath().normalize()).toString());
        if (links.contains(link)) {
            return;
        }
        links.add(link);
        Files.createDirectories(directory);
        Path temp = Files.createTempFile(directory, ".links-", ".tmp");
        try {
            Files.writeString(temp, GSON.toJson(links));
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    int detachUnless(Map<Path, Path> keep, Iterable<ModSyncSpec> configured) throws IOException {
        Set<Path> visited = new HashSet<>();
        for (Link entry : links) {
            Path local = game.resolve(entry.local).normalize();
            Path target = directory.resolve(entry.target).normalize();
            if (!local.startsWith(game) || local.equals(game)
                    || !target.startsWith(directory) || directory.relativize(target).getNameCount() != 2) {
                throw new IOException("Invalid link receipt in " + file);
            }
            detach(local, target, keep, visited);
        }
        // Adopt links from versions before receipts existed, but only when their target is this group.
        if (Files.isDirectory(directory)) {
            for (ModSyncSpec spec : knownSpecs(configured)) {
                for (ModSyncSpec.Root root : spec.roots) {
                    Path base = game.resolve(root.path).normalize();
                    if (!base.startsWith(game) || base.equals(game) || !Files.isDirectory(base)) {
                        continue;
                    }
                    Path target = directory.resolve(spec.modId).resolve(root.syncName());
                    try (var children = Files.list(base)) {
                        for (Path local : children.filter(Files::isSymbolicLink).toList()) {
                            if (DirOps.linksTo(local, target)) {
                                if (target.equals(keep.get(local))) {
                                    record(local, target);
                                } else {
                                    detach(local, target, keep, visited);
                                }
                            }
                        }
                    }
                }
            }
        }
        return visited.size();
    }

    private void detach(Path local, Path target, Map<Path, Path> keep, Set<Path> visited) throws IOException {
        if (!target.equals(keep.get(local)) && DirOps.linksTo(local, target) && visited.add(local)) {
            DirOps.detach(local, target, true);
            Diag.info("LINK: detached %s from %s", local, target);
        }
    }

    static void detachLegacyAliases(Path game, Group group, Iterable<ModSyncSpec> configured) throws IOException {
        Path baseGame = game.toAbsolutePath().normalize();
        for (String alias : group.aliases.keySet()) {
            String member = group.canonicalOf(alias);
            if (member == null) {
                continue;
            }
            var aliasVars = new StorageIdentity(alias, alias, group.nameOf(alias)).vars();
            var memberVars = new StorageIdentity(member, member, group.nameOf(member)).vars();
            for (ModSyncSpec spec : knownSpecs(configured)) {
                for (ModSyncSpec.Root root : spec.roots) {
                    String from = root.legacyName(aliasVars);
                    String to = root.legacyName(memberVars);
                    Path rootPath = baseGame.resolve(root.path).normalize();
                    if (from == null || to == null || from.equals(to)
                            || !rootPath.startsWith(baseGame) || rootPath.equals(baseGame)
                            || !Files.isDirectory(rootPath)) {
                        continue;
                    }
                    if ("dir".equals(root.mode)) {
                        DirOps.detach(rootPath.resolve(from), rootPath.resolve(to), true);
                    } else {
                        try (var entries = Files.list(rootPath)) {
                            for (Path link : entries.filter(Files::isSymbolicLink).toList()) {
                                String suffix = root.suffix(from, link.getFileName().toString());
                                if (suffix != null) {
                                    DirOps.detach(link, rootPath.resolve(to + suffix), false);
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private static List<ModSyncSpec> knownSpecs(Iterable<ModSyncSpec> configured) {
        List<ModSyncSpec> specs = new ArrayList<>(ModSpecs.defaults());
        configured.forEach(specs::add);
        return specs;
    }
}
