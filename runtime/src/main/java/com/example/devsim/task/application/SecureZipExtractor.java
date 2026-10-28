package com.example.devsim.task.application;

import com.example.devsim.shared.error.ApiException;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipFile;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Enumeration;

/**
 * BE-003（实施方案 §7.4）：任务包 ZIP 的安全解压。
 * 防御四类经典攻击：
 * 1. Zip Slip——条目含绝对路径、盘符路径或 ".." 段时拒绝（逐条目前校验）；
 * 2. 符号链接逃逸——ZIP 条目声明 unix symlink 时拒绝（unix mode 只存在于中央目录，
 *    因此必须基于可寻址的 ZipFile 读取，不能用纯流式 ZipInputStream）；
 * 3. 压缩炸弹——按解压后实际写出字节计数（不信条目声明尺寸），单文件/总量超限即中止；
 * 4. 文件数量超限——条目数超限即中止。
 * 恶意输入一律 400（TASK_PACKAGE_UNSAFE / TASK_PACKAGE_LIMIT_EXCEEDED）。
 * 目标目录的创建与清理由调用方负责。
 */
public class SecureZipExtractor {

    private static final int BUFFER = 64 * 1024;

    private final int maxFiles;
    private final long maxFileBytes;
    private final long maxTotalBytes;

    public SecureZipExtractor() {
        this(TaskPackageManifestBuilder.DEFAULT_MAX_FILES,
                TaskPackageManifestBuilder.DEFAULT_MAX_FILE_BYTES,
                TaskPackageManifestBuilder.DEFAULT_MAX_TOTAL_BYTES);
    }

    public SecureZipExtractor(int maxFiles, long maxFileBytes, long maxTotalBytes) {
        this.maxFiles = maxFiles;
        this.maxFileBytes = maxFileBytes;
        this.maxTotalBytes = maxTotalBytes;
    }

    /** 解压 zipFile 到 targetDir（须已存在）。返回写入的常规文件数。 */
    public int extract(Path zipFile, Path targetDir) {
        Path root = targetDir.toAbsolutePath().normalize();
        int files = 0;
        int entryCount = 0;
        long totalBytes = 0;
        byte[] buffer = new byte[BUFFER];
        try (ZipFile zip = ZipFile.builder().setPath(zipFile).get()) {
            Enumeration<ZipArchiveEntry> entries = zip.getEntries();
            while (entries.hasMoreElements()) {
                ZipArchiveEntry entry = entries.nextElement();
                if (++entryCount > maxFiles * 2L) {
                    throw limitExceeded("archive contains too many entries, including directories");
                }
                String name = entry.getName();
                if (name == null || name.isBlank()) {
                    continue;
                }
                if (entry.isUnixSymlink()) {
                    throw unsafe("symlink entries are not allowed: " + name);
                }
                Path dest = resolveSafe(root, name);
                if (entry.isDirectory()) {
                    Files.createDirectories(dest);
                    continue;
                }
                if (++files > maxFiles) {
                    throw limitExceeded("archive exceeds " + maxFiles + " files");
                }
                Files.createDirectories(dest.getParent());
                long written = 0;
                try (InputStream in = zip.getInputStream(entry);
                     OutputStream out = Files.newOutputStream(dest)) {
                    int read;
                    while ((read = in.read(buffer)) != -1) {
                        written += read;
                        totalBytes += read;
                        if (written > maxFileBytes) {
                            throw limitExceeded("file " + name + " exceeds " + maxFileBytes + " bytes");
                        }
                        if (totalBytes > maxTotalBytes) {
                            throw limitExceeded("archive exceeds " + maxTotalBytes + " bytes uncompressed");
                        }
                        out.write(buffer, 0, read);
                    }
                }
            }
        } catch (ApiException e) {
            throw e;
        } catch (IOException e) {
            throw ApiException.badRequest("TASK_PACKAGE_ZIP_INVALID", "Unreadable zip: " + e.getMessage());
        }
        return files;
    }

    /** Zip Slip：规范化后必须仍位于目标根内；同时拒绝绝对路径与盘符路径。 */
    static Path resolveSafe(Path root, String entryName) {
        if (entryName.startsWith("/") || entryName.startsWith("\\")
                || entryName.matches("^[A-Za-z]:.*")) {
            throw unsafe("absolute path entry: " + entryName);
        }
        Path dest = root.resolve(entryName).normalize();
        if (!dest.startsWith(root)) {
            throw unsafe("entry escapes target directory: " + entryName);
        }
        return dest;
    }

    private static ApiException unsafe(String message) {
        return ApiException.badRequest("TASK_PACKAGE_UNSAFE", message);
    }

    private static ApiException limitExceeded(String message) {
        return ApiException.badRequest("TASK_PACKAGE_LIMIT_EXCEEDED", message);
    }
}
