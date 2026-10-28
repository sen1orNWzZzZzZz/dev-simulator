package com.example.devsim.task.application;

import com.example.devsim.shared.error.ApiException;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/**
 * BE-003（实施方案 §7.4）：任务包规范化 manifest 与全包 digest。
 * digest 覆盖包内全部有效文件（task.yaml、starter/**、fixtures/**、tests/** 等），
 * 任一文件任一字节变化都会改变 package digest；与主机路径、文件 mtime 无关。
 *
 * 规范化规则（唯一性关键）：
 * 1. 相对路径统一为 POSIX 分隔符并按字典序排序；
 * 2. 每个条目一行 {@code path + NUL + size + NUL + sha256hex + LF}；
 * 3. package digest = 全部条目字节流的 SHA-256。
 *
 * 安全边界：符号链接目标必须仍在包根内（防逃逸）；文件数量/单文件/总量超限即拒绝。
 */
@Service
@Profile("!cli")
public class TaskPackageManifestBuilder {

    /** 默认上限（可被 ZIP 入口复用）：2000 文件 / 单文件 16 MiB / 总量 128 MiB。 */
    public static final int DEFAULT_MAX_FILES = 2000;
    public static final long DEFAULT_MAX_FILE_BYTES = 16L * 1024 * 1024;
    public static final long DEFAULT_MAX_TOTAL_BYTES = 128L * 1024 * 1024;

    private final int maxFiles;
    private final long maxFileBytes;
    private final long maxTotalBytes;

    public TaskPackageManifestBuilder() {
        this(DEFAULT_MAX_FILES, DEFAULT_MAX_FILE_BYTES, DEFAULT_MAX_TOTAL_BYTES);
    }

    public TaskPackageManifestBuilder(int maxFiles, long maxFileBytes, long maxTotalBytes) {
        this.maxFiles = maxFiles;
        this.maxFileBytes = maxFileBytes;
        this.maxTotalBytes = maxTotalBytes;
    }

    public PackageManifest build(Path packageDir) {
        Path root = packageDir.toAbsolutePath().normalize();
        if (!Files.isDirectory(root)) {
            throw ApiException.badRequest("TASK_PACKAGE_NOT_FOUND", "Not a directory: " + packageDir);
        }
        final Path realRoot;
        try {
            realRoot = root.toRealPath();
        } catch (IOException e) {
            throw ApiException.badRequest("TASK_PACKAGE_NOT_FOUND", "Unreadable directory: " + packageDir);
        }

        List<Entry> entries = new ArrayList<>();
        long totalBytes = 0;
        try (var stream = Files.walk(root)) {
            List<Path> paths = stream.filter(p -> !p.equals(root)).limit(maxFiles * 4L + 1).toList();
            if (paths.size() > maxFiles * 4L) throw limitExceeded("package contains too many filesystem entries");
            for (Path path : paths) {
                if (Files.isDirectory(path)) {
                    continue;
                }
                // 符号链接逃逸检查：真实路径必须仍在包根内
                Path real = path.toRealPath();
                if (!real.startsWith(realRoot)) {
                    throw ApiException.badRequest("TASK_PACKAGE_UNSAFE",
                            "Symlink escapes package root: " + root.relativize(path));
                }
                if (!Files.isRegularFile(real)) {
                    continue; // FIFO/socket 等特殊文件不纳入制品
                }
                long size = Files.size(real);
                if (size > maxFileBytes) {
                    throw limitExceeded("file " + root.relativize(path) + " exceeds " + maxFileBytes + " bytes");
                }
                totalBytes += size;
                if (totalBytes > maxTotalBytes) {
                    throw limitExceeded("package exceeds " + maxTotalBytes + " bytes in total");
                }
                if (entries.size() >= maxFiles) {
                    throw limitExceeded("package exceeds " + maxFiles + " files");
                }
                entries.add(new Entry(toPosix(root.relativize(path)), size, sha256(real, maxFileBytes)));
            }
        } catch (ApiException e) {
            throw e;
        } catch (IOException e) {
            throw ApiException.badRequest("TASK_PACKAGE_UNREADABLE", "Failed to scan package: " + e.getMessage());
        }
        entries.sort(java.util.Comparator.comparing(Entry::path));
        return new PackageManifest(digestOf(entries), List.copyOf(entries), totalBytes);
    }

    /** 规范化序列化后的全包 digest（路径/大小/内容哈希三元组的 SHA-256）。 */
    public static String digestOf(List<Entry> entries) {
        MessageDigest md = newSha256();
        for (Entry e : entries) {
            md.update(e.path().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            md.update((byte) 0);
            md.update(Long.toString(e.size()).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            md.update((byte) 0);
            md.update(e.sha256().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            md.update((byte) '\n');
        }
        return HexFormat.of().formatHex(md.digest());
    }

    public static String sha256(Path file) throws IOException {
        return sha256(file, DEFAULT_MAX_FILE_BYTES);
    }

    private static String sha256(Path file, long maxBytes) throws IOException {
        MessageDigest md = newSha256();
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buffer = new byte[64 * 1024];
            long bytes = 0;
            for (int count; (count = in.read(buffer)) != -1;) {
                bytes += count;
                if (bytes > maxBytes) throw limitExceeded("file grew beyond its byte limit while being hashed");
                md.update(buffer, 0, count);
            }
        }
        return HexFormat.of().formatHex(md.digest());
    }

    static String sha256Bytes(byte[] content) {
        return HexFormat.of().formatHex(newSha256().digest(content));
    }

    private static MessageDigest newSha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String toPosix(Path relative) {
        return relative.toString().replace('\\', '/');
    }

    private static ApiException limitExceeded(String message) {
        return ApiException.badRequest("TASK_PACKAGE_LIMIT_EXCEEDED", message);
    }

    /**
     * @param packageDigest 规范化全包 SHA-256
     * @param entries       按 POSIX 相对路径排序的文件清单
     * @param totalBytes    全部文件总字节数
     */
    public record PackageManifest(String packageDigest, List<Entry> entries, long totalBytes) {
    }

    public record Entry(String path, long size, String sha256) {
    }
}
