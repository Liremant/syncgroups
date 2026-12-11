package com.craftsync.syncgroups;

import com.craftsync.syncgroups.core.Diag;
import com.craftsync.syncgroups.core.DirOps;
import com.craftsync.syncgroups.core.GroupsStore;
import com.craftsync.syncgroups.core.SessionManager;
import com.craftsync.syncgroups.core.SyncEngine;
import com.craftsync.syncgroups.integration.PathsConfig;
import com.craftsync.syncgroups.integration.RedirectSupport;
import com.craftsync.syncgroups.integration.SyncMode;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.multiplayer.ServerReconfigScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public class SyncGroupsMod implements ClientModInitializer {
    public static final String MOD_ID = "syncgroups";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    private static PathsConfig config;
    private static GroupsStore store;
    private static SyncEngine engine;
    private static SessionManager session;
    private static Thread conversion;

    public static PathsConfig config() {
        return config;
    }

    public static GroupsStore store() {
        return store;
    }

    public static SyncEngine engine() {
        return engine;
    }

    @Override
    public void onInitializeClient() {
        FabricLoader loader = FabricLoader.getInstance();
        Path gameDir = loader.getGameDir();
        Path root = gameDir.resolve("config/syncgroups");
        migrateLegacyRoot(gameDir, root);
        Diag.init(root.resolve("diagnostics.log"));
        Diag.session("Sync Groups starting (v" + loader.getModContainer(MOD_ID).orElseThrow()
                .getMetadata().getVersion().getFriendlyString() + ")");
        Diag.info("ENV: gameDir=%s java=%s os=%s", gameDir,
                System.getProperty("java.version"), System.getProperty("os.name"));

        config = PathsConfig.loadOrCreate(root.resolve("paths.json"));
        SyncMode mode = config.mode();
        if (mode == SyncMode.SYMLINK) {
            String problem = DirOps.probeSymlinkSupport(root.resolve(".probe"));
            if (problem != null) {
                Diag.warn("MODE: using copies because symlinks failed (%s). On Windows enable Developer Mode.", problem);
                mode = SyncMode.COPY;
            }
        }
        config.startIn(mode);
        store = new GroupsStore(root.resolve("groups.json"));
        engine = new SyncEngine(gameDir, root, config, loader::isModLoaded, RedirectSupport::available);
        session = new SessionManager(engine, store, config);

        Diag.info("CONFIG: mode=%s (configured=%s), groups=%d, installed specs=%s", mode.id(), config.syncMode,
                store.all().size(), engine.activeSpecs().stream().map(spec -> spec.modId).toList());
        conversion = Thread.ofPlatform().daemon().name("syncgroups-mode").start(() -> {
            for (var group : store.all()) {
                Diag.info("MODE: group '%s': %s", group.tag, engine.convertMode(group.id, store));
            }
        });

        // INIT is the fallback for clients that bypass ConnectScreen entirely.
        ClientPlayConnectionEvents.INIT.register((handler, client) -> prepareJoin(handler.getServerData()));
        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> {
            ServerData server = handler.getServerData();
            if (server != null) {
                session.onWorldJoined(server.ip);
            }
        });
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            var screen = client.gui.screen();
            session.tick(client.getConnection() != null || screen instanceof ConnectScreen
                    || screen instanceof ServerReconfigScreen);
        });
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            session.awaitPendingPush(5000);
            try {
                conversion.join(5000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, "syncgroups-shutdown"));
    }

    public static void prepareJoin(ServerData server) {
        if (session != null && server != null && !server.isRealm() && !server.isLan()) {
            try {
                // Startup may still be detaching an old link. Don't let it run after mods open storage.
                conversion.join();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            if (!session.onLogin(server, server.ip, server.name)) {
                toast(Component.translatable("syncgroups.toast.title"),
                        Component.translatable("syncgroups.toast.joinSkipped"));
            }
        }
    }

    public static void afterPendingPushes(Runnable edit) {
        session.afterPendingPushes(edit);
    }

    public static void finishJoin() {
        if (session != null) {
            session.onDisconnect();
        }
    }

    public static String storageAddress(ServerData server, String modId, String original) {
        return session == null || server == null || server.isRealm() || server.isLan()
                ? original : session.storageAddress(server.ip, modId, original);
    }

    public static String storageName(ServerData server, String modId) {
        return session == null || server == null || server.isRealm() || server.isLan()
                ? null : session.storageName(server.ip, modId, null);
    }

    public static boolean saveMode(SyncMode mode) {
        String previous = config.syncMode;
        config.syncMode = mode.id();
        if (!saveConfig()) {
            config.syncMode = previous;
            return false;
        }
        return true;
    }

    private static void migrateLegacyRoot(Path gameDir, Path newRoot) {
        Path oldRoot = gameDir.resolve("syncgroups");
        if (!Files.isDirectory(oldRoot) || Files.exists(newRoot)) {
            return;
        }
        try {
            Files.createDirectories(newRoot.getParent());
            Files.move(oldRoot, newRoot);
            Diag.info("MIGRATE: moved %s -> %s", oldRoot, newRoot);
        } catch (IOException e) {
            Diag.error("MIGRATE: could not move " + oldRoot + "; old data left untouched", e);
        }
    }

    private static final SystemToast.SystemToastId TOAST_ID = new SystemToast.SystemToastId();

    public static void toast(Component title, Component message) {
        Minecraft client = Minecraft.getInstance();
        client.execute(() -> SystemToast.addOrUpdate(client.gui.toastManager(), TOAST_ID, title, message));
    }

    public static boolean saveConfig() {
        try {
            PathsConfig.save(engine.rootDir.resolve("paths.json"), config);
            return true;
        } catch (IOException | RuntimeException e) {
            Diag.error("CONFIG: failed to save from settings screen", e);
            return false;
        }
    }
}
