package com.craftsync.syncgroups.core;

import com.craftsync.syncgroups.integration.ModSyncSpec;
import com.craftsync.syncgroups.integration.PathsConfig;
import com.craftsync.syncgroups.integration.SyncMode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Exercises the join and teardown paths without loading Minecraft. */
public final class StorageRegression {
    public static void main(String[] args) throws Exception {
        Path temp = Files.createTempDirectory("syncgroups-test-");
        try {
            exercise(temp);
            System.out.println("Storage regressions passed");
        } finally {
            DirOps.deleteTree(temp);
        }
    }

    private static void exercise(Path game) throws Exception {
        Path root = game.resolve("config/syncgroups");
        Path groupsFile = root.resolve("groups.json");
        write(groupsFile, """
                {"groups":[{"id":"group","tag":"Group","servers":["primary.test","second.test","third.test"],
                "names":{"primary.test":"Primary Server"},"mods":[],"aliases":{"alias.test":"primary.test"}}]}
                """);
        GroupsStore store = new GroupsStore(groupsFile);
        Group group = store.byServer("alias.test").orElseThrow();
        check(group.mods == null, "Legacy empty allowlist kept its default");
        PathsConfig config = new PathsConfig();
        config.mods.put("bobby", new ModSyncSpec("bobby", "files", "none",
                new ModSyncSpec.Root(".bobby", "dir", "{server}")));
        config.mods.put("litematica", new ModSyncSpec("litematica", "files", "none",
                new ModSyncSpec.Root("config/litematica", "prefix", "litematica_{server}")));
        SyncEngine engine = new SyncEngine(game, root, config, id -> true, id -> true);
        SessionManager session = new SessionManager(engine, store, config);
        Path primary = game.resolve(".bobby/primary.test");
        Path alias = game.resolve(".bobby/alias.test");
        Path shared = root.resolve("group/bobby/_bobby");
        Path litematica = game.resolve("config/litematica");
        Path canonicalJson = litematica.resolve("litematica_primary.test.json");
        Path aliasJson = litematica.resolve("litematica_alias.test.json");
        Path neighbor = litematica.resolve("litematica_alias.test.net.json");
        write(primary.resolve("data"), "original");
        write(canonicalJson, "settings");
        write(neighbor, "unrelated");
        check(engine.pullForJoin(group, "primary.test", "Primary Server"), "First member seeds the group");
        Files.createSymbolicLink(alias, primary.getFileName());
        Files.createSymbolicLink(aliasJson, canonicalJson.getFileName());
        Path oldProfile = litematica.resolve("litematica_alias.test_dim_old.json");
        Files.createSymbolicLink(oldProfile, Path.of("litematica_primary.test_dim_old.json"));
        Path foreignLink = alias.resolveSibling("unrelated.test");
        Files.createSymbolicLink(foreignLink, primary.getFileName());
        engine.convertMode(group.id, store);
        check(!Files.isSymbolicLink(alias) && Files.readString(alias.resolve("data")).equals("original"),
                "Startup materializes legacy alias directory links");
        check(!Files.isSymbolicLink(aliasJson) && Files.readString(aliasJson).equals("settings"),
                "Startup materializes legacy alias JSON links");
        check(!DirOps.exists(oldProfile) && DirOps.linksTo(foreignLink, primary),
                "Migration removes dangling alias JSON links and preserves unrelated links");

        Object aliasConnection = new Object();
        check(session.onLogin(aliasConnection, "alias.test", "Alias"), "Alias prepares its own copy");
        check(Files.readString(aliasJson).equals("settings") && Files.isRegularFile(aliasJson), "Prefix uses the joined address");
        check(Files.readString(neighbor).equals("unrelated"), "Longer server names keep their profiles");
        session.tick(false);
        check(markers(root) == 0, "An unsuccessful connection has no dirty marker");
        check(session.onLogin(aliasConnection, "alias.test", "Alias"), "The same server can reconnect");
        session.onWorldJoined("alias.test");
        check(markers(root) == 2, "A world starts dirty tracking for copied roots");
        write(alias.resolve("data"), "copy update");
        write(litematica.resolve("litematica_alias.test_dim_end.json"), "end data");
        check(session.onLogin(aliasConnection, "alias.test", "Alias"), "Duplicate INIT leaves storage open");
        session.onDisconnect();
        session.awaitPendingPush(5000);
        check(markers(root) == 0 && Files.readString(shared.resolve("data")).equals("copy update"), "Exit publishes alias writes");
        check(engine.pullForJoin(group, "primary.test", "Primary Server"), "Primary can pull the new snapshot");
        check(Files.readString(litematica.resolve("litematica_primary.test_dim_end.json")).equals("end data"),
                "New alias files appear under the other address");

        check(session.onLogin(aliasConnection, "alias.test", "Alias"), "A copy session can crash before publishing");
        session.onWorldJoined("alias.test");
        write(alias.resolve("data"), "unpublished");
        engine.changeMods(group.id, List.of("litematica"), store);
        check(engine.recoverDirtyMarkers(store.byId(group.id).orElseThrow()), "An opted-out mod does not block recovery");
        check(markers(root) == 1 && Files.readString(shared.resolve("data")).equals("copy update"),
                "A disabled mod's marker survives without publishing its data");
        engine.changeMods(group.id, null, store);
        write(alias.resolve("data"), "copy update");
        session.onDisconnect();
        session.awaitPendingPush(5000);

        config.startIn(SyncMode.SYMLINK);
        check(session.onLogin(aliasConnection, "alias.test", "Alias"), "Symlink join");
        session.onWorldJoined("alias.test");
        check(DirOps.linksTo(alias, shared) && markers(root) == 1, "Only the prefix root is copied in symlink mode");
        session.onDisconnect();
        session.awaitPendingPush(5000);
        engine.changeMods(group.id, List.of(), store);
        check(!Files.isSymbolicLink(alias) && Files.readString(alias.resolve("data")).equals("copy update"),
                "Selecting no mods materializes managed links");
        check(new GroupsStore(groupsFile).byId(group.id).orElseThrow().mods.isEmpty(), "No mods survives reload");
        engine.changeMods(group.id, null, store);
        check(session.onLogin(aliasConnection, "alias.test", "Alias"), "Alias can rejoin after enabling mods");
        session.onDisconnect();
        check(DirOps.linksTo(alias, shared), "Symlink recreated for enabled mod");
        Group updated = store.byId(group.id).orElseThrow().copyOf();
        updated.aliases.clear();
        store.update(updated);
        engine.convertMode(group.id, store);
        check(!Files.isSymbolicLink(alias) && Files.readString(alias.resolve("data")).equals("copy update"),
                "Reconciliation detaches a removed alias");

        updated = store.byId(group.id).orElseThrow().copyOf();
        updated.aliases.put("alias.test", "primary.test");
        store.update(updated);
        config.startIn(SyncMode.REDIRECT);
        engine.convertMode(group.id, store);
        check(session.onLogin(aliasConnection, "alias.test", "Alias"), "Redirected alias prepares storage");
        check(session.storageAddress("alias.test", "bobby", "alias.test").equals("primary.test"), "Canonical address exposed to the mod");
        check(session.storageName("alias.test", "bobby", "Alias").equals("Primary Server"), "Canonical name kept separately");
        check(session.storageAddress("other.test", "bobby", "other.test").equals("other.test"), "An unrelated address has no redirect");
        session.onWorldJoined("alias.test");
        write(primary.resolve("data"), "redirect update");
        session.onDisconnect();
        check(markers(root) == 0, "Redirect has no copy markers");
        config.startIn(SyncMode.COPY);
        check(session.onLogin(aliasConnection, "alias.test", "Alias"), "First copy join exports redirected data");
        check(Files.readString(alias.resolve("data")).equals("redirect update"), "Alias received the latest redirect writes");
        session.tick(false);

        Path unexpected = game.resolve(".bobby/second.test");
        write(unexpected, "keep this file");
        check(!session.onLogin(new Object(), "second.test", "Second"), "Unexpected file aborts the pull");
        check(Files.readString(unexpected).equals("keep this file"), "An unexpected file stays intact");
        session.tick(false);

        config.startIn(SyncMode.SYMLINK);
        check(session.onLogin(aliasConnection, "alias.test", "Alias"), "Alias relinked before dissolve");
        session.onDisconnect();
        Path nestedLink = shared.resolve("nested-link");
        Files.createSymbolicLink(nestedLink, Path.of("data"));
        try {
            engine.dissolveGroup(group, store);
            throw new AssertionError("A failed copy-out must prevent archiving the link target");
        } catch (IOException expected) {
            check(store.byId(group.id).isPresent() && DirOps.linksTo(alias, shared),
                    "A failed dissolve preserves metadata and the working link");
        }
        Files.delete(nestedLink);
        engine.dissolveGroup(group, store);
        check(store.all().isEmpty() && !Files.isSymbolicLink(alias), "Dissolve does not leave a dangling managed link");
        check(Files.readString(alias.resolve("data")).equals("redirect update"), "Dissolve preserves the alias's copy");

        Path sameData = primary.resolve("data");
        Path otherName = primary.resolve("data-link");
        Files.createLink(otherName, sameData);
        try {
            DirOps.copyTree(sameData, otherName);
            throw new AssertionError("A different path to the same file can never be a copy destination");
        } catch (IOException expected) {
            check(Files.readString(sameData).equals("redirect update"), "The source survived the identity check");
        }
    }

    private static long markers(Path root) throws IOException {
        try (var files = Files.walk(root)) {
            return files.filter(p -> p.getFileName().toString().startsWith(".active_")).count();
        }
    }

    private static void write(Path path, String content) throws IOException {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }

    private static void check(boolean expected, String message) {
        if (!expected) {
            throw new AssertionError(message);
        }
    }
}
