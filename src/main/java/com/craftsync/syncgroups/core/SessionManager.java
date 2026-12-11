package com.craftsync.syncgroups.core;

import com.craftsync.syncgroups.integration.PathsConfig;
import com.craftsync.syncgroups.integration.SyncMode;

import java.io.IOException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** A connection attempt becomes a writable sync session only when it reaches play. */
public final class SessionManager {
    private final SyncEngine engine;
    private final GroupsStore store;
    private final PathsConfig config;
    private final ThreadPoolExecutor pushes = new ThreadPoolExecutor(1, 1, 10, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(), work -> Thread.ofPlatform().daemon().name("syncgroups-push").unstarted(work));

    private record Attempt(Object connection, SyncEngine.Join join) {}
    private volatile Attempt attempt;
    private boolean joined;
    private long lastPushAt;

    public SessionManager(SyncEngine engine, GroupsStore store, PathsConfig config) {
        this.engine = engine;
        this.store = store;
        this.config = config;
        pushes.allowCoreThreadTimeOut(true);
    }

    /** The token is the ServerData instance carried from ConnectScreen into the play listener. */
    public synchronized boolean onLogin(Object connection, String address, String name) {
        if (attempt != null && attempt.connection == connection) {
            return true; // INIT is a fallback, not a second pull or notification.
        }
        endSession();
        String key = ServerKey.normalize(address);
        if (key.isEmpty() || connection == null) {
            return true;
        }
        // Finish the previous disconnect push before recovering markers or replacing local data.
        try {
            pushes.submit(() -> {}).get();
            SyncEngine.Join prepared = engine.prepareJoin(store, new StorageIdentity(key, address, name));
            attempt = new Attempt(connection, prepared);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            attempt = new Attempt(connection, null);
            Diag.error("JOIN: sync skipped for " + key, e);
        }
        return false;
    }

    public synchronized void onWorldJoined(String address) {
        if (attempt == null || attempt.join == null || joined
                || !ServerKey.normalize(address).equals(attempt.join.joined().key())) {
            return;
        }
        joined = true;
        lastPushAt = System.currentTimeMillis();
        try {
            engine.markJoined(attempt.join, store);
        } catch (IOException | RuntimeException e) {
            Diag.error("JOIN: could not write recovery markers", e);
        }
    }

    public String storageAddress(String connectedAddress, String modId, String original) {
        StorageIdentity target = redirect(connectedAddress, modId);
        return target == null ? original : target.address();
    }

    public String storageName(String connectedAddress, String modId, String original) {
        StorageIdentity target = redirect(connectedAddress, modId);
        return target == null || target.name() == null ? original : target.name();
    }

    private StorageIdentity redirect(String connectedAddress, String modId) {
        Attempt current = attempt;
        return current == null || current.join == null
                || !ServerKey.normalize(connectedAddress).equals(current.join.joined().key())
                ? null : current.join.redirects().get(modId);
    }

    /** Call after world teardown, including the mods' final on-world-unload saves. */
    public synchronized void onDisconnect() {
        endSession();
    }

    public synchronized void tick(boolean connectingOrPlaying) {
        if (!connectingOrPlaying) {
            endSession();
            return;
        }
        if (joined && config.activeMode() != SyncMode.REDIRECT
                && System.currentTimeMillis() - lastPushAt >= Math.max(1, config.periodicPushMinutes) * 60_000L
                && pushes.getActiveCount() == 0 && pushes.getQueue().isEmpty()) {
            lastPushAt = System.currentTimeMillis();
            schedulePush(attempt.join, false);
        }
    }

    private void endSession() {
        Attempt previous = attempt;
        attempt = null;
        if (joined && previous != null && config.activeMode() != SyncMode.REDIRECT) {
            schedulePush(previous.join, true);
        }
        joined = false;
    }

    /** Group edits run after pending disconnect writes, before the next join's pull. */
    public void afterPendingPushes(Runnable edit) {
        pushes.execute(edit);
    }

    private void schedulePush(SyncEngine.Join join, boolean leaving) {
        pushes.execute(() -> {
            try {
                engine.push(join, store, leaving);
            } catch (IOException | RuntimeException e) {
                Diag.error("PUSH: " + join.joined().key(), e);
            }
        });
    }

    public void awaitPendingPush(long timeoutMs) {
        try {
            pushes.submit(() -> {}).get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            Diag.warn("SHUTDOWN: the last push may still be running (%s)", e);
        }
    }
}
