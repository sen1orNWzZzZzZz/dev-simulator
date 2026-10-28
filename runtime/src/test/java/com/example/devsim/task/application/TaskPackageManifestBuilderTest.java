package com.example.devsim.task.application;

import com.example.devsim.shared.error.ApiException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * BE-003 验收：starter/fixtures/tests 任一字节变化都会改变 package digest；
 * 规范化与主机路径/目录名无关；符号链接逃逸与超限被拒绝。
 */
class TaskPackageManifestBuilderTest {

    private final TaskPackageManifestBuilder builder = new TaskPackageManifestBuilder();

    @TempDir
    Path workDir;

    private Path samplePackage(String name) throws Exception {
        Path dir = Files.createDirectories(workDir.resolve(name));
        Files.writeString(dir.resolve("task.yaml"), "apiVersion: simulator.dev/v1alpha1\n");
        Files.writeString(Files.createDirectories(dir.resolve("starter")).resolve("main.py"), "print('hi')\n");
        Files.writeString(Files.createDirectories(dir.resolve("fixtures")).resolve("seed.sql"), "select 1;\n");
        Files.writeString(Files.createDirectories(dir.resolve("tests")).resolve("test.sh"), "true\n");
        return dir;
    }

    @Test
    void sameContentSameDigestRegardlessOfLocation() throws Exception {
        var a = builder.build(samplePackage("pkg-a"));
        var b = builder.build(samplePackage("pkg-b"));
        assertThat(a.packageDigest()).isEqualTo(b.packageDigest());
        assertThat(a.entries()).hasSize(4);
    }

    @Test
    void starterByteChangeChangesPackageDigest() throws Exception {
        Path pkg = samplePackage("pkg");
        String before = builder.build(pkg).packageDigest();
        Files.writeString(pkg.resolve("starter/main.py"), "print('hi!')\n"); // 单字节变化
        assertThat(builder.build(pkg).packageDigest()).isNotEqualTo(before);
    }

    @Test
    void fixtureByteChangeChangesPackageDigest() throws Exception {
        Path pkg = samplePackage("pkg");
        String before = builder.build(pkg).packageDigest();
        Files.writeString(pkg.resolve("fixtures/seed.sql"), "select 2;\n");
        assertThat(builder.build(pkg).packageDigest()).isNotEqualTo(before);
    }

    @Test
    void testFileChangeChangesPackageDigest() throws Exception {
        Path pkg = samplePackage("pkg");
        String before = builder.build(pkg).packageDigest();
        Files.writeString(pkg.resolve("tests/test.sh"), "false\n");
        assertThat(builder.build(pkg).packageDigest()).isNotEqualTo(before);
    }

    @Test
    void addedFileChangesPackageDigest() throws Exception {
        Path pkg = samplePackage("pkg");
        String before = builder.build(pkg).packageDigest();
        Files.writeString(pkg.resolve("starter/extra.txt"), "x");
        assertThat(builder.build(pkg).packageDigest()).isNotEqualTo(before);
    }

    @Test
    void fileCountLimitEnforced() throws Exception {
        Path pkg = samplePackage("pkg"); // 4 个文件
        var limited = new TaskPackageManifestBuilder(3, Long.MAX_VALUE, Long.MAX_VALUE);
        assertThatThrownBy(() -> limited.build(pkg))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).code()).isEqualTo("TASK_PACKAGE_LIMIT_EXCEEDED"));
        // 恰好等于上限可通过
        assertThat(new TaskPackageManifestBuilder(4, Long.MAX_VALUE, Long.MAX_VALUE)
                .build(pkg).entries()).hasSize(4);
    }

    @Test
    void singleFileSizeLimitEnforced() throws Exception {
        Path pkg = samplePackage("pkg");
        var limited = new TaskPackageManifestBuilder(100, 4, Long.MAX_VALUE);
        assertThatThrownBy(() -> limited.build(pkg))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).code()).isEqualTo("TASK_PACKAGE_LIMIT_EXCEEDED"));
    }

    @Test
    void excessiveEmptyDirectoriesAreBounded() throws Exception {
        Path pkg = Files.createDirectories(workDir.resolve("directories"));
        for (int i = 0; i < 9; i++) Files.createDirectory(pkg.resolve("dir-" + i));
        assertThatThrownBy(() -> new TaskPackageManifestBuilder(2, 1024, 4096).build(pkg))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).code()).isEqualTo("TASK_PACKAGE_LIMIT_EXCEEDED"));
    }

    @Test
    void totalSizeLimitEnforced() throws Exception {
        Path pkg = samplePackage("pkg");
        var limited = new TaskPackageManifestBuilder(100, Long.MAX_VALUE, 10);
        assertThatThrownBy(() -> limited.build(pkg))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).code()).isEqualTo("TASK_PACKAGE_LIMIT_EXCEEDED"));
    }

    @Test
    void symlinkEscapingRootRejected() throws Exception {
        Path pkg = samplePackage("pkg");
        Path outside = Files.writeString(workDir.resolve("secret.txt"), "top-secret");
        Path link = pkg.resolve("starter/leak.txt");
        try {
            Files.createSymbolicLink(link, outside);
        } catch (UnsupportedOperationException | java.io.IOException | SecurityException e) {
            org.junit.jupiter.api.Assumptions.assumeTrue(false,
                    "当前环境不允许创建符号链接（Windows 非开发者模式），跳过");
        }
        assertThatThrownBy(() -> builder.build(pkg))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).code()).isEqualTo("TASK_PACKAGE_UNSAFE"));
    }
}
