package com.example.devsim.task.application;

import com.example.devsim.shared.error.ApiException;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * BE-003 验收（实施方案场景 C）：非法路径 ZIP 被拒绝——Zip Slip、绝对路径、
 * 符号链接、压缩炸弹、文件数量超限；合法包正常落盘。
 */
class SecureZipExtractorTest {

    @TempDir
    Path targetDir;

    private Path zipFileOf(java.util.function.Consumer<ZipArchiveOutputStream> writer) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ZipArchiveOutputStream zip = new ZipArchiveOutputStream(bos)) {
            writer.accept(zip);
        }
        Path zipFile = Files.createTempFile("test-", ".zip");
        Files.write(zipFile, bos.toByteArray());
        return zipFile;
    }

    private static void put(ZipArchiveOutputStream zip, String name, String content) {
        try {
            ZipArchiveEntry entry = new ZipArchiveEntry(name);
            zip.putArchiveEntry(entry);
            zip.write(content.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            zip.closeArchiveEntry();
        } catch (java.io.IOException e) {
            throw new RuntimeException(e);
        }
    }

    @Test
    void happyPathExtractsRegularFiles() throws Exception {
        Path zipFile = zipFileOf(z -> {
            put(z, "task.yaml", "apiVersion: simulator.dev/v1alpha1\n");
            put(z, "starter/main.py", "print('hi')\n");
        });
        int files = new SecureZipExtractor().extract(zipFile, targetDir);
        assertThat(files).isEqualTo(2);
        assertThat(Files.readString(targetDir.resolve("starter/main.py"))).contains("print");
    }

    @Test
    void zipSlipRejected() throws Exception {
        Path zipFile = zipFileOf(z -> put(z, "../../evil.txt", "pwned"));
        assertThatThrownBy(() -> new SecureZipExtractor().extract(zipFile, targetDir))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).code()).isEqualTo("TASK_PACKAGE_UNSAFE"));
        assertThat(targetDir.getParent().resolve("evil.txt")).doesNotExist();
    }

    @Test
    void absolutePathRejected() throws Exception {
        Path zipFile = zipFileOf(z -> put(z, "/etc/cron.d/evil", "pwned"));
        assertThatThrownBy(() -> new SecureZipExtractor().extract(zipFile, targetDir))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).code()).isEqualTo("TASK_PACKAGE_UNSAFE"));
    }

    @Test
    void windowsDrivePathRejected() throws Exception {
        Path zipFile = zipFileOf(z -> put(z, "C:/Windows/evil.dll", "pwned"));
        assertThatThrownBy(() -> new SecureZipExtractor().extract(zipFile, targetDir))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).code()).isEqualTo("TASK_PACKAGE_UNSAFE"));
    }

    @Test
    void symlinkEntryRejected() throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ZipArchiveOutputStream zip = new ZipArchiveOutputStream(bos)) {
            ZipArchiveEntry link = new ZipArchiveEntry("starter/link");
            link.setUnixMode(0120777); // S_IFLNK | 0777
            zip.putArchiveEntry(link);
            zip.write("/etc/passwd".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            zip.closeArchiveEntry();
        }
        Path zipFile = Files.createTempFile("symlink-", ".zip");
        Files.write(zipFile, bos.toByteArray());
        assertThatThrownBy(() -> new SecureZipExtractor().extract(zipFile, targetDir))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).code()).isEqualTo("TASK_PACKAGE_UNSAFE"));
    }

    @Test
    void compressionBombStoppedByActualBytes() throws Exception {
        // 声明小尺寸但解压出大量字节（炸弹以实际写出字节判定，不信声明值）
        Path zipFile = zipFileOf(z -> put(z, "bomb.txt", "x".repeat(4096)));
        var limited = new SecureZipExtractor(100, Long.MAX_VALUE, 1024);
        assertThatThrownBy(() -> limited.extract(zipFile, targetDir))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).code()).isEqualTo("TASK_PACKAGE_LIMIT_EXCEEDED"));
    }

    @Test
    void fileCountLimitEnforced() throws Exception {
        Path zipFile = zipFileOf(z -> {
            put(z, "a.txt", "a");
            put(z, "b.txt", "b");
        });
        var limited = new SecureZipExtractor(1, Long.MAX_VALUE, Long.MAX_VALUE);
        assertThatThrownBy(() -> limited.extract(zipFile, targetDir))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).code()).isEqualTo("TASK_PACKAGE_LIMIT_EXCEEDED"));
    }

    @Test
    void directoryEntriesCannotBypassArchiveLimit() throws Exception {
        Path zipFile = zipFileOf(z -> {
            for (int i = 0; i < 5; i++) put(z, "dir-" + i + "/", "");
        });
        assertThatThrownBy(() -> new SecureZipExtractor(2, 1024, 4096).extract(zipFile, targetDir))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).code()).isEqualTo("TASK_PACKAGE_LIMIT_EXCEEDED"));
    }
}
