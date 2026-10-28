package com.example.devsim.sandbox.infrastructure;

import com.example.devsim.sandbox.domain.ProvisionRequest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.dockerjava.api.DockerClient;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

/** Installs the frozen contract outside the writable volume. Reference answers are never injected. */
final class PythonWorkspaceInstaller {
    private PythonWorkspaceInstaller() {}

    static Path packageRoot(ProvisionRequest request) throws IOException {
        if (request.workspace() == null || request.workspace().hostPath() == null) return null;
        Path starter = Path.of(request.workspace().hostPath()).toRealPath();
        if (starter.getParent() == null || starter.getParent().getParent() == null) return null;
        Path root = starter.getParent().getParent();
        Path marker = root.resolve("workspace.json");
        if (!Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS)) return null;
        if (!starter.equals(root.resolve("workspace/starter")) || !"/workspace".equals(request.workspace().containerPath())) throw new IOException("Invalid Python workspace layout");
        JsonNode contract = new ObjectMapper().readTree(Files.readString(marker));
        if (!"devsim.workspace/v1".equals(contract.path("schemaVersion").asText())) throw new IOException("Invalid Python workspace contract");
        return root;
    }

    static void install(DockerClient docker, String container, Path root) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var tar = new TarArchiveOutputStream(bytes)) {
            tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
            directory(tar, "workspace", 10001);
            tree(tar, root.resolve("workspace/starter"), "workspace", 10001);
            directory(tar, "opt", 0);
            directory(tar, "opt/devsim", 0);
            directory(tar, "opt/devsim/course", 0);
            file(tar, "opt/devsim/course/workspace.json", Files.readAllBytes(root.resolve("workspace.json")), 0);
            directory(tar, "opt/devsim/course/tests", 0);
            tree(tar, root.resolve("ide-tests"), "opt/devsim/course/tests", 0);
            for (String resource : java.util.List.of("workspace_agent.py", "debug_agent.py")) {
                try (var input = PythonWorkspaceInstaller.class.getResourceAsStream("/python/" + resource)) {
                    if (input == null) throw new IOException("Missing workspace agent");
                    file(tar, "opt/devsim/" + resource, input.readAllBytes(), 0);
                }
            }
            directory(tar, "devsim", 0);
            directory(tar, "devsim/author", 10001);
        }
        docker.copyArchiveToContainerCmd(container).withRemotePath("/")
                .withTarInputStream(new ByteArrayInputStream(bytes.toByteArray())).exec();
    }

    private static void tree(TarArchiveOutputStream tar, Path root, String prefix, int uid) throws IOException {
        if (!Files.exists(root)) return;
        try (var paths = Files.walk(root)) {
            for (Path path : paths.sorted().toList()) {
                if (path.equals(root)) continue;
                String name = prefix + "/" + root.relativize(path).toString().replace('\\', '/');
                if (Files.isSymbolicLink(path)) throw new IOException("Symlink in Python workspace");
                if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) directory(tar, name, uid);
                else if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) file(tar, name, Files.readAllBytes(path), uid);
                else throw new IOException("Special file in Python workspace");
            }
        }
    }
    private static void directory(TarArchiveOutputStream tar, String name, int uid) throws IOException {
        var entry = new TarArchiveEntry(name + "/");
        entry.setMode(0755); entry.setUserId(uid); entry.setGroupId(uid);
        tar.putArchiveEntry(entry); tar.closeArchiveEntry();
    }
    private static void file(TarArchiveOutputStream tar, String name, byte[] bytes, int uid) throws IOException {
        var entry = new TarArchiveEntry(name);
        entry.setMode(uid == 0 ? 0444 : 0644); entry.setUserId(uid); entry.setGroupId(uid); entry.setSize(bytes.length);
        tar.putArchiveEntry(entry); tar.write(bytes); tar.closeArchiveEntry();
    }
}
