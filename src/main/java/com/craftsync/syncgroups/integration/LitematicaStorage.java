package com.craftsync.syncgroups.integration;

import java.util.function.Supplier;

/** Other MaLiLib clients keep their own world names. */
public final class LitematicaStorage {
    private static final ThreadLocal<Boolean> LOOKUP = new ThreadLocal<>();

    private LitematicaStorage() {}

    public static String duringLookup(Supplier<String> lookup) {
        if (inLookup()) {
            return lookup.get();
        }
        LOOKUP.set(true);
        try {
            return lookup.get();
        } finally {
            LOOKUP.remove();
        }
    }

    public static boolean inLookup() {
        return LOOKUP.get() != null;
    }
}
