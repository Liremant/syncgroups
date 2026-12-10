package com.craftsync.syncgroups.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.stream.Stream;

/** File operations that never follow a link when removing or replacing it. */
public final class DirOps {
    private DirOps() {
    }

    public static boolean exists(Path path) {
        return Files.exists(path, LinkOption.NOFOLLOW_LINKS);
    }

    static boolean existsAndNonEmpty(Path dir) throws IOException {
        if (Files.notExists(dir, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        try (Stream<Path> entries = Files.list(dir)) {
            return entries.findAny().isPresent();
        }
    }

    public static void copyTree(Path from, Path to) throws IOException {
        if (overlaps(from, to)) {
            throw new IOException("Refusing to copy overlapping paths: " + from + " and " + to);
        }
        if (Files.isSymbolicLink(from)) {
            throw new IOException("Refusing to copy a symlink: " + from);
        }
        if (Files.isRegularFile(from)) {
            Files.createDirectories(to.getParent());
            Files.copy(from, to, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
            return;
        }
        if (!Files.isDirectory(from)) {
            throw new IOException("Expected a file or directory: " + from);
        }
        deleteTree(to);
        try (Stream<Path> entries = Files.walk(from)) {
            for (Path source : entries.toList()) {
                Path dest = to.resolve(from.relativize(source));
                if (Files.isDirectory(source, LinkOption.NOFOLLOW_LINKS)) {
                    Files.createDirectories(dest);
                } else if (Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) {
                    Files.copy(source, dest, StandardCopyOption.COPY_ATTRIBUTES);
                } else {
                    throw new IOException("Refusing to copy a link or special file: " + source);
                }
            }
        }
    }

    public static void deleteTree(Path path) throws IOException {
        if (path == null || !exists(path)) {
            return;
        }
        try (Stream<Path> entries = Files.walk(path)) {
            for (Path entry : entries.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(entry);
            }
        }
    }

    public static void moveTree(Path from, Path to) throws IOException {
        if (exists(to) || overlaps(from, to)) {
            throw new IOException("Refusing to move " + from + " onto " + to);
        }
        Files.createDirectories(to.getParent());
        try {
            Files.move(from, to);
        } catch (IOException e) {
            // A backup may be on another volume. Stage the copy before removing the source.
            if (Files.isSymbolicLink(from) || exists(to)) {
                throw e;
            }
            Path work = scratch(to);
            try {
                Path copy = work.resolve("data");
                copyTree(from, copy);
                Files.move(copy, to);
                deleteTree(from);
            } finally {
                deleteTree(work);
            }
        }
    }

    public static long sizeOf(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            return 0;
        }
        try (Stream<Path> entries = Files.walk(dir)) {
            long size = 0;
            for (Path path : entries.toList()) {
                if (Files.isRegularFile(path)) {
                    size += Files.size(path);
                }
            }
            return size;
        }
    }

    /** A false match would discard a backup. Compare bytes, including large region files. */
    public static boolean sameContent(Path a, Path b) {
        try {
            if (Files.isRegularFile(a, LinkOption.NOFOLLOW_LINKS)
                    && Files.isRegularFile(b, LinkOption.NOFOLLOW_LINKS)) {
                return Files.size(a) == Files.size(b)
                        && Files.getLastModifiedTime(a).equals(Files.getLastModifiedTime(b))
                        && Files.mismatch(a, b) == -1;
            }
            if (Files.isDirectory(a, LinkOption.NOFOLLOW_LINKS)
                    && Files.isDirectory(b, LinkOption.NOFOLLOW_LINKS)) {
                try (Stream<Path> left = Files.list(a); Stream<Path> right = Files.list(b)) {
                    var files = left.toList();
                    return files.size() == right.count() && files.stream()
                            .allMatch(path -> sameContent(path, b.resolve(path.getFileName())));
                }
            }
        } catch (IOException | java.io.UncheckedIOException e) {
            return false;
        }
        return false;
    }

    static Path scratch(Path target) throws IOException {
        Files.createDirectories(target.getParent());
        return Files.createTempDirectory(target.getParent(), ".syncgroups-");
    }

    /** Install prepared data. If installation fails, return the old entry to its path. */
    static void install(Path prepared, Path target, Path backup) throws IOException {
        if (overlaps(prepared, target)) {
            throw new IOException("Refusing to replace overlapping paths: " + prepared + " and " + target);
        }
        installPrepared(prepared, target, backup);
    }

    private static void installPrepared(Path prepared, Path target, Path backup) throws IOException {
        if (backup != null && overlaps(target, backup)) {
            throw new IOException("Backup overlaps storage: " + backup + " and " + target);
        }
        Path displaced = null;
        Path work = null;
        try {
            if (exists(target)) {
                work = backup == null ? scratch(target) : null;
                Path old = backup == null ? work.resolve("previous") : backup;
                moveTree(target, old);
                displaced = old;
            }
            Files.move(prepared, target);
        } catch (IOException | RuntimeException failure) {
            if (displaced != null) {
                try {
                    moveTree(displaced, target);
                } catch (IOException rollback) {
                    failure.addSuppressed(rollback);
                    Diag.error("REPLACE: previous data kept at " + displaced, rollback);
                    work = null; // Do not clean up the only copy.
                }
            }
            throw failure;
        } finally {
            if (work != null) {
                deleteTree(work);
            }
        }
    }

    public static boolean isSymlink(Path path) {
        return path != null && Files.isSymbolicLink(path);
    }

    public static void replaceWithRelativeSymlink(Path link, Path target) throws IOException {
        replaceWithRelativeSymlink(link, target, null);
    }

    static void replaceWithRelativeSymlink(Path link, Path target, Path backup) throws IOException {
        if (linksTo(link, target)) {
            return;
        }
        if (overlaps(link, target) || (exists(link) && !Files.isDirectory(link, LinkOption.NOFOLLOW_LINKS))
                || !Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Refusing unsafe link: " + link + " -> " + target);
        }
        Files.createDirectories(link.getParent());
        // Stage in the final parent so Windows recognizes the relative target as a directory.
        Path staged = Files.createTempFile(link.getParent(), ".syncgroups-link-", ".tmp");
        try {
            Files.delete(staged);
            Path relative = link.getParent().toRealPath().relativize(target.toRealPath());
            Files.createSymbolicLink(staged, relative);
            installPrepared(staged, link, backup);
        } catch (UnsupportedOperationException | IllegalArgumentException e) {
            throw new IOException("Could not create symlink " + link + " -> " + target, e);
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    /** Materialize only a link whose destination we recognize, staging before touching it. */
    static void detach(Path link, Path target, boolean directory) throws IOException {
        if (!linksTo(link, target)) {
            return;
        }
        Path work = scratch(link);
        try {
            Path copy = work.resolve("data");
            if (Files.exists(target)) {
                Path source = target.toRealPath();
                if (directory ? !Files.isDirectory(source) : !Files.isRegularFile(source)) {
                    throw new IOException("Unexpected link target: " + target);
                }
                if (overlaps(source, work)) {
                    throw new IOException("Refusing to detach overlapping paths: " + link + " and " + source);
                }
                copyTree(source, copy);
            } else if (!Files.notExists(target)) {
                throw new IOException("Cannot read link target: " + target);
            } else if (directory) {
                Files.createDirectory(copy);
            } else {
                Files.delete(link); // An already-dangling legacy file link contains no data.
                return;
            }
            // copy and link resolve to different trees even though link and target don't.
            install(copy, link, null);
        } finally {
            deleteTree(work);
        }
    }

    public static String probeSymlinkSupport(Path scratchDir) {
        try {
            Files.createDirectories(scratchDir);
            Path work = Files.createTempDirectory(scratchDir, "link-");
            try {
                Path target = Files.createDirectory(work.resolve("target"));
                Path link = Files.createSymbolicLink(work.resolve("link"), target.getFileName());
                return Files.isSameFile(link, target) ? null : "link does not resolve to its target";
            } finally {
                deleteTree(work);
            }
        } catch (UnsupportedOperationException | IOException e) {
            return e.toString();
        }
    }

    public static boolean linksTo(Path link, Path target) {
        if (!isSymlink(link)) {
            return false;
        }
        try {
            Path stored = Files.readSymbolicLink(link);
            Path destination = link.getParent().toRealPath().resolve(stored).normalize();
            Path expected = target.toAbsolutePath().normalize();
            // Compare the actual link destination, not the end of a chain of other links.
            return destination.equals(expected)
                    || destination.equals(resolved(expected.getParent()).resolve(expected.getFileName()));
        } catch (IOException e) {
            return false;
        }
    }

    public static boolean sameLocation(Path a, Path b) {
        if (a == null || b == null) {
            return false;
        }
        if (a.toAbsolutePath().normalize().equals(b.toAbsolutePath().normalize())) {
            return true;
        }
        try {
            return Files.isSameFile(a, b);
        } catch (IOException e) {
            return false;
        }
    }

    public static boolean overlaps(Path a, Path b) {
        if (sameLocation(a, b)) {
            return true;
        }
        Path left = resolved(a.toAbsolutePath().normalize());
        Path right = resolved(b.toAbsolutePath().normalize());
        return left.startsWith(right) || right.startsWith(left);
    }

    private static Path resolved(Path path) {
        try {
            return path.toRealPath();
        } catch (IOException e) {
            Path parent = path.getParent();
            return parent == null ? path : resolved(parent).resolve(path.getFileName());
        }
    }
}
