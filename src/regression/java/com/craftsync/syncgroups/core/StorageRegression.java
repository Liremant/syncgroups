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
            exerciseEdit(temp.resolve("edit"));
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
        editMods(engine, store, group.id, List.of("litematica"));
        check(engine.recoverDirtyMarkers(store.byId(group.id).orElseThrow()), "An opted-out mod does not block recovery");
        check(markers(root) == 1 && Files.readString(shared.resolve("data")).equals("copy update"),
                "A disabled mod's marker survives without publishing its data");
        editMods(engine, store, group.id, null);
        write(alias.resolve("data"), "copy update");
        session.onDisconnect();
        session.awaitPendingPush(5000);

        config.startIn(SyncMode.SYMLINK);
        check(session.onLogin(aliasConnection, "alias.test", "Alias"), "Symlink join");
        session.onWorldJoined("alias.test");
        check(DirOps.linksTo(alias, shared) && markers(root) == 1, "Only the prefix root is copied in symlink mode");
        session.onDisconnect();
        session.awaitPendingPush(5000);
        editMods(engine, store, group.id, List.of());
        check(!Files.isSymbolicLink(alias) && Files.readString(alias.resolve("data")).equals("copy update"),
                "Selecting no mods materializes managed links");
        check(new GroupsStore(groupsFile).byId(group.id).orElseThrow().mods.isEmpty(), "No mods survives reload");
        editMods(engine, store, group.id, null);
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

    private static void exerciseEdit(Path game) throws Exception {
        Path root = game.resolve("config/syncgroups");
        Path groupsFile = root.resolve("groups.json");
        write(groupsFile, """
                {"format":2,"groups":[
                  {"id":"existing","tag":"Old name","createdAt":42,"servers":["one.test","two.test"],
                   "names":{"one.test":"First","two.test":"Second"},"aliases":{"alt.test":"one.test"},"mods":["bobby"]},
                  {"id":"other","tag":"Other","servers":["taken.test"],"aliases":{"taken-alias.test":"taken.test"}}
                ]}
                """);
        var store = new GroupsStore(groupsFile);
        var config = new PathsConfig();
        config.mods.put("bobby", new ModSyncSpec("bobby", "files", "none",
                new ModSyncSpec.Root(".bobby", "dir", "{server}")));
        config.mods.put("litematica", new ModSyncSpec("litematica", "files", "none",
                new ModSyncSpec.Root("config/litematica", "prefix", "litematica_{server}")));
        var engine = new SyncEngine(game, root, config, id -> true, id -> true);
        var session = new SessionManager(engine, store, config);
        Group group = store.byId("existing").orElseThrow();
        Path shared = root.resolve("existing/bobby/_bobby");
        Path first = game.resolve(".bobby/one.test");
        Path alias = game.resolve(".bobby/alt.test");
        Path added = game.resolve(".bobby/Third.test");
        write(shared.resolve("data"), "shared");
        write(added.resolve("data"), "local");
        Path oldProfile = root.resolve("existing/litematica/config_litematica/litematica_one.test.json");
        write(oldProfile, "legacy group profile");

        config.startIn(SyncMode.SYMLINK);
        check(session.onLogin(new Object(), "alt.test", "Alt"), "Alias joins before editing");
        session.onDisconnect();
        check(DirOps.linksTo(alias, shared), "Initial alias uses its managed link");

        Group draft = group.copyOf();
        draft.servers = List.of("taken.test", "two.test");
        expectRejected(engine, store, draft, groupsFile);
        draft.servers = List.of("taken-alias.test", "two.test");
        expectRejected(engine, store, draft, groupsFile);
        draft.servers = List.of("two.test", "TWO.test");
        expectRejected(engine, store, draft, groupsFile);
        draft.servers = List.of();
        expectRejected(engine, store, draft, groupsFile);
        check(DirOps.linksTo(alias, shared), "Invalid edits do not touch managed links");

        draft.servers = List.of("third.test", "two.test", "one.test");
        draft.rememberAddress("third.test", "Third.test");
        draft.rememberName("third.test", "Third server");
        draft.tag = "Renamed";
        draft.color = "#123456";
        draft.mods = List.of("bobby", "litematica");
        engine.editGroup(draft, store);
        Group saved = new GroupsStore(groupsFile).byId("existing").orElseThrow();
        check(saved.servers.equals(List.of("one.test", "two.test", "third.test")), "Retained servers keep their order");
        check(saved.createdAt == 42 && saved.tag.equals("Renamed") && saved.colorInt() == 0xFF123456,
                "All group details save under the original identity");
        check(saved.syncsMod("litematica") && saved.nameOf("third.test").equals("Third server"), "An existing group accepts a new mod and a server");
        check(Files.readString(added.resolve("data")).equals("local"), "Editing never replaces the added server's files");

        draft = saved.copyOf();
        draft.servers = List.of("third.test");
        engine.editGroup(draft, store);
        saved = new GroupsStore(groupsFile).byId("existing").orElseThrow();
        check(saved.servers.equals(List.of("third.test")) && saved.aliases.isEmpty(), "Removing the alias target keeps the group and removes its alias");
        check(!Files.isSymbolicLink(alias) && Files.readString(alias.resolve("data")).equals("shared"), "Removed aliases get independent storage");
        check(saved.addressOf("third.test").equals("Third.test"), "Raw address is preserved across reload");

        config.startIn(SyncMode.COPY);
        var reloaded = new GroupsStore(groupsFile);
        session = new SessionManager(engine, reloaded, config);
        check(session.onLogin(new Object(), "Third.test", "Third server"), "New member and enabled mod are prepared on join");
        session.onWorldJoined("Third.test");
        Path profile = game.resolve("config/litematica/litematica_Third.test.json");
        check(Files.readString(profile).equals("legacy group profile"), "Legacy profiles still load after the first member was removed and the file reloaded");
        check(Files.readString(added.resolve("data")).equals("shared"), "New member uses the existing snapshot");
        try (var backups = Files.walk(root.resolve("existing/_backups"))) {
            check(backups.filter(Files::isRegularFile).anyMatch(p -> {
                try {
                    return Files.readString(p).equals("local");
                } catch (IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            }), "The new member's old data was backed up on join");
        }
        write(added.resolve("data"), "last write");
        session.onDisconnect();
        var disabled = reloaded.byId("existing").orElseThrow().copyOf();
        disabled.mods = List.of();
        var finished = new java.util.concurrent.CompletableFuture<Void>();
        session.afterPendingPushes(() -> {
            try {
                engine.editGroup(disabled, reloaded);
                finished.complete(null);
            } catch (Exception e) {
                finished.completeExceptionally(e);
            }
        });
        finished.get(5, java.util.concurrent.TimeUnit.SECONDS);
        check(Files.readString(shared.resolve("data")).equals("last write"), "A queued edit waits for the disconnect push");
    }

    private static void editMods(SyncEngine engine, GroupsStore store, String id, List<String> mods) throws IOException {
        Group draft = store.byId(id).orElseThrow().copyOf();
        draft.mods = mods;
        engine.editGroup(draft, store);
    }

    private static void expectRejected(SyncEngine engine, GroupsStore store, Group draft, Path groupsFile) throws IOException {
        String before = Files.readString(groupsFile);
        try {
            engine.editGroup(draft, store);
            throw new AssertionError("Invalid group edit was accepted");
        } catch (IOException expected) {
            check(Files.readString(groupsFile).equals(before), "Invalid edit leaves metadata unchanged");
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
