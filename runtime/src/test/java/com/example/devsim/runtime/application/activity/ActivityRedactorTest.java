package com.example.devsim.runtime.application.activity;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** 脱敏管线（ADR-002 D5）：秘密命中只留类别+参数个数+HMAC 摘要；普通命令全量保留。 */
class ActivityRedactorTest {

    private final ActivityRedactor redactor = new ActivityRedactor("test-key");

    @Test
    void normalCommandIsKeptVerbatim() {
        var view = redactor.redactCommand("redis-cli SET k v");
        assertThat(view.sensitive()).isFalse();
        assertThat(view.command()).isEqualTo("redis-cli SET k v");
        assertThat(view.digest()).isNull();
    }

    @Test
    void secretAssignmentLeavesOnlyCategoryAndDigest() {
        var view = redactor.redactCommand("export TOKEN=supersecret");
        assertThat(view.sensitive()).isTrue();
        assertThat(view.command()).isNull();
        assertThat(view.category()).isEqualTo("export");
        assertThat(view.argCount()).isEqualTo(1);
        assertThat(view.digest()).isNotBlank();
        assertThat(view.digest()).doesNotContain("supersecret");
    }

    @Test
    void authorizationHeaderAndBearerAreSensitive() {
        assertThat(redactor.redactCommand("curl -H 'Authorization: Basic c3VwZXI=' http://x").sensitive()).isTrue();
        assertThat(redactor.redactCommand("curl -H 'Bearer abcdefgh12345' http://x").sensitive()).isTrue();
    }

    @Test
    void privateKeyBlockIsSensitive() {
        assertThat(redactor.redactCommand("cat <<EOF\n-----BEGIN PRIVATE KEY-----\nEOF").sensitive()).isTrue();
    }

    @Test
    void highEntropyTokenIsSensitiveButLongPathIsNot() {
        assertThat(redactor.redactCommand("echo aB3dE5fG7hI9jK1lM3nO5pQ7").sensitive()).isTrue();
        assertThat(redactor.redactCommand("cd /usr/lib/x86_64-linux-gnu/somelib").sensitive()).isFalse();
    }

    @Test
    void hmacDigestIsDeterministicPerKey() {
        var other = new ActivityRedactor("test-key");
        assertThat(redactor.redactCommand("export TOKEN=x").digest())
                .isEqualTo(other.redactCommand("export TOKEN=x").digest());
        var differentKey = new ActivityRedactor("other-key");
        assertThat(redactor.redactCommand("export TOKEN=x").digest())
                .isNotEqualTo(differentKey.redactCommand("export TOKEN=x").digest());
    }

    @Test
    void ansiAndOscSequencesAreStripped() {
        var view = redactor.redactCommand("[31mredis-cli[0m ping");
        assertThat(view.command()).isEqualTo("redis-cli ping");
        // OSC: ESC ] ... BEL
        assertThat(redactor.stripControlSequences("]0;titledone")).isEqualTo("done");
    }

    @Test
    void longCommandIsTruncated() {
        String longCommand = "echo " + "x".repeat(5000);
        var view = redactor.redactCommand(longCommand);
        assertThat(view.command()).hasSize(ActivityRedactor.MAX_COMMAND_CHARS);
    }

    @Test
    void oversizedPayloadIsReplacedWithTruncatedMarker() {
        String big = "{\"data\":\"" + "y".repeat(9000) + "\"}";
        assertThat(redactor.capPayloadJson(big)).isEqualTo("{\"truncated\":true}");
    }
}
