package com.craftsync.syncgroups.integration;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * How to locate the per-server data of one supported mod, and how to treat it.
 * Persisted in paths.json so users/maintainers can fix paths for a new mod
 * version without touching code (spec §2).
 *
 * Placeholders inside patterns, substituted from the server identity:
 * {@code {server}} (address as typed), {@code {host}}, {@code {port}},
 * {@code {name}} (server-list entry name).
 */
public class ModSyncSpec {

    public String modId;
    /** "files" (readability/size check) or "sqlite" (header + PRAGMA when driver present). */
    public String integrity = "files";
    /** "none" or "probe-lock" — how to wait for the mod to release its files on disconnect. */
    public String closeWait = "none";
    public List<Root> roots = new ArrayList<>();

    public ModSyncSpec() {
    }

    public ModSyncSpec(String modId, String integrity, String closeWait, Root... roots) {
        this.modId = modId;
        this.integrity = integrity;
        this.closeWait = closeWait;
        this.roots.addAll(List.of(roots));
    }

    /** Distant Horizons escapes its default NAME_ONLY storage folder. */
    public static String distantHorizonsFolder(String name) {
        name = name.replaceAll("[\\\\/:*?\"<>|]", "");
        return name.isBlank() ? null : java.net.URLEncoder.encode(name, java.nio.charset.StandardCharsets.UTF_8)
                .replace("-", "%2D").replace("_", "%5F").replace(".", "%2E");
    }

    /**
     * One storage root of a mod, relative to the game dir.
     * mode "dir": each server's data is the subdirectory {@code pattern}.
     * mode "prefix": each server's data is every entry (file or dir) under the
     * root whose name starts with the substituted {@code pattern} — e.g.
     * Litematica's {@code litematica_<address>*.json} files.
     */
    public static class Root {
        public String path;
        public String mode = "dir";
        public String pattern;

        public Root() {
        }

        public Root(String path, String mode, String pattern) {
            this.path = path;
            this.mode = mode;
            this.pattern = pattern;
        }

        /**
         * Filesystem-safe per-server name this root resolves to for the given vars
         * (the folder name in dir mode, the file prefix in prefix mode). Null when a
         * placeholder has no value — same contract as {@link #resolvePrimary}.
         */
        public String resolveName(Map<String, String> vars) {
            String name = substitute(pattern, vars);
            if (name == null || name.isBlank()) {
                return null;
            }
            if ("Distant_Horizons_server_data".equals(path) && "{name}".equals(pattern)) {
                return distantHorizonsFolder(name);
            }
            return safe(name);
        }

        public String legacyName(Map<String, String> vars) {
            String name = substitute(pattern, vars);
            return name == null || name.isBlank() ? null : safe(name);
        }

        /** Return the address-independent part of a matching filename. */
        public String suffix(String prefix, String filename) {
            if (!filename.startsWith(prefix)) {
                return null;
            }
            String suffix = filename.substring(prefix.length());
            if ("config/litematica".equals(path) && "litematica_{server}".equals(pattern)
                    && !suffix.equals(".json") && !(suffix.startsWith("_dim_") && suffix.endsWith(".json"))) {
                return null; // a.example and a.example.net aren't the same profile
            }
            return suffix;
        }

        /** Stable folder name for this root inside the group's sync dir. */
        public String syncName() {
            return path.replaceAll("[^a-zA-Z0-9]", "_");
        }

        /** Includes dangling and unexpected entries so callers can verify their type. */
        public List<Path> resolveExisting(Path gameDir, Map<String, String> vars) throws java.io.IOException {
            Path entry = resolvePrimary(gameDir, vars);
            if (entry == null || Files.notExists(entry.getParent())) {
                return List.of();
            }
            if ("prefix".equals(mode)) {
                String prefix = entry.getFileName().toString();
                try (Stream<Path> s = Files.list(entry.getParent())) {
                    return s.filter(p -> suffix(prefix, p.getFileName().toString()) != null).toList();
                }
            }
            return Files.notExists(entry, java.nio.file.LinkOption.NOFOLLOW_LINKS) ? List.of() : List.of(entry);
        }

        /** Null when the name is unresolved. Never interprets the root itself as per-server data. */
        public Path resolvePrimary(Path gameDir, Map<String, String> vars) {
            String name = resolveName(vars);
            if (name == null) {
                return null;
            }
            Path base = gameDir.resolve(path).normalize();
            if (!base.startsWith(gameDir) || base.equals(gameDir)) {
                throw new IllegalArgumentException("Storage root must be inside the game directory: " + path);
            }
            return base.resolve(name);
        }

        /**
         * Null when a placeholder this pattern uses has no value. {@code {port}}
         * may legitimately be empty (an address without a port); the others may
         * not, because an empty value resolves to the shared root directory.
         */
        private static String substitute(String pattern, Map<String, String> vars) {
            if (pattern == null || pattern.matches("\\.+")) {
                return null;
            }
            String s = pattern;
            for (String ph : new String[]{"name", "server", "host"}) {
                if (!s.contains("{" + ph + "}")) {
                    continue;
                }
                String value = vars.get(ph);
                // All-dot values are path noise, not names: "." and ".." would
                // resolve back to the root itself or its parent.
                if (value == null || value.isBlank() || value.matches("\\.+")) {
                    return null;
                }
                s = s.replace("{" + ph + "}", value);
            }
            s = s.replace("{port}", vars.getOrDefault("port", ""));
            return s.matches("\\.+") ? null : s;
        }

        private static String safe(String name) {
            // '%' is allowed so mod-specific escapes (e.g. Xaero's %us%) survive intact.
            // Dots are kept (Xaero's Multiplayer_mc.example.com) but a ".." is not a
            // name: a server-list entry called ".." would otherwise escape the root.
            // Known limit: ".." -> "__" can collide ("a..b" vs "a__b") in one sync
            // folder; a real server name with ".." is rare enough to accept.
            return name.replace("..", "__").replaceAll("[^a-zA-Z0-9._% -]", "_");
        }
    }
}
