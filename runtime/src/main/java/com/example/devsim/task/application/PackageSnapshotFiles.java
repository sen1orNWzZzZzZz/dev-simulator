package com.example.devsim.task.application;

import com.example.devsim.shared.error.ApiException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Comparator;

/** Bounded, verified copies. Recursive cleanup is restricted to directories created by this helper. */
public final class PackageSnapshotFiles {
    private static final String TEMP_PREFIX = ".devsim-stage-";

    private PackageSnapshotFiles() {
    }

    public static Path temporary(Path parent) throws IOException {
        Files.createDirectories(parent);
        return Files.createTempDirectory(parent.toAbsolutePath().normalize(), TEMP_PREFIX);
    }

    public static void copy(Path source, Path target, TaskPackageManifestBuilder.PackageManifest manifest) throws IOException {
        Path root = source.toRealPath();
        Path destination = target.toAbsolutePath().normalize();
        for (var entry : manifest.entries()) {
            Path input = root.resolve(entry.path()).normalize();
            Path output = destination.resolve(entry.path()).normalize();
            if (!input.startsWith(root) || !input.toRealPath().startsWith(root) || !output.startsWith(destination)) {
                throw ApiException.badRequest("TASK_PACKAGE_UNSAFE", "Manifest path escapes package root");
            }
            Files.createDirectories(output.getParent());
            // Open the resolved regular file; never copy a symbolic link into the resulting snapshot.
            try (var in = Files.newInputStream(input.toRealPath(), LinkOption.NOFOLLOW_LINKS);
                 var out = Files.newOutputStream(output)) {
                byte[] buffer = new byte[64 * 1024];
                long written = 0;
                for (int count; (count = in.read(buffer)) != -1;) {
                    written += count;
                    if (written > entry.size()) {
                        throw ApiException.badRequest("PACKAGE_SOURCE_CHANGED", "Source changed during snapshot: " + entry.path());
                    }
                    out.write(buffer, 0, count);
                }
            }
            if (Files.size(output) != entry.size() || !TaskPackageManifestBuilder.sha256(output).equals(entry.sha256())) {
                throw ApiException.badRequest("PACKAGE_SOURCE_CHANGED", "Source changed during snapshot: " + entry.path());
            }
        }
    }

    public static void verify(Path snapshot, TaskPackageManifestBuilder.PackageManifest expected) {
        try (var files = Files.walk(snapshot)) {
            var entries = files.iterator();
            int count = 0;
            while (entries.hasNext()) {
                Path entry = entries.next();
                if (++count > TaskPackageManifestBuilder.DEFAULT_MAX_FILES * 4
                        || Files.isSymbolicLink(entry)
                        || (!Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS) && !Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS))) {
                    throw ApiException.badRequest("ARTIFACT_INTEGRITY_FAILED", "Snapshot contains unsafe or excessive filesystem entries");
                }
            }
        } catch (IOException e) {
            throw ApiException.badRequest("ARTIFACT_INTEGRITY_FAILED", "Snapshot cannot be read");
        }
        var actual = new TaskPackageManifestBuilder().build(snapshot);
        if (!expected.packageDigest().equals(actual.packageDigest()) || !expected.entries().equals(actual.entries())) {
            throw ApiException.badRequest("ARTIFACT_INTEGRITY_FAILED", "Snapshot content does not match its manifest");
        }
    }

    public static void deleteTemporary(Path directory) throws IOException {
        Path root = directory.toAbsolutePath().normalize();
        if (!root.getFileName().toString().startsWith(TEMP_PREFIX)) {
            throw new IllegalArgumentException("Refusing to delete a directory not created as a temporary snapshot");
        }
        if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) return;
        try (var files = Files.walk(root)) {
            for (Path file : files.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(file);
            }
        }
    }
}
