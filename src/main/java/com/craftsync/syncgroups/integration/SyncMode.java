package com.craftsync.syncgroups.integration;

import java.util.Locale;

public enum SyncMode {
    COPY, SYMLINK, REDIRECT;

    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static SyncMode fromId(String id) {
        if (SYMLINK.id().equalsIgnoreCase(id)) {
            return SYMLINK;
        }
        return REDIRECT.id().equalsIgnoreCase(id) ? REDIRECT : COPY;
    }
}
