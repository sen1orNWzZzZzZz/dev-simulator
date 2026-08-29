package com.example.devsim.runtime.application.activity;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HexFormat;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 操作事件入库前脱敏（ADR-002 D5 / RFC §9.2）：所有来源（含 PLATFORM）一律过此管线。
 * <p>
 * 命令命中秘密特征（password=/token=/Authorization/Bearer/私钥块/高熵串）时不留原文，
 * 只保留命令类别（首词）+ 参数个数 + HMAC-SHA256 摘要——HMAC 用平台密钥，
 * 防止对低熵命令做 sha256 字典暴破；QA 侧仍可验证"学员是否跑过某条候选命令"。
 * 宁严勿宽：长 hex/base64 标识符（如镜像 digest）会被误判为秘密而只留摘要，可接受。
 */
@Component
public class ActivityRedactor {

    /** 单条命令保留上限（字符）；与 hook 侧单行 < PIPE_BUF(4096) 对齐。 */
    static final int MAX_COMMAND_CHARS = 2000;
    /** 最终 payload_json 上限（字节）。 */
    static final int MAX_PAYLOAD_BYTES = 4096;

    /** ANSI CSI / OSC 终端控制序列。 */
    private static final Pattern ANSI = Pattern.compile(
            "\\u001b\\[[0-9;?]*[ -/]*[@-~]|\\u001b\\][^\\u0007\\u001b]*(?:\\u0007|\\u001b\\\\)|\\u001b[@-Z\\\\-_]");
    private static final Pattern SECRET_KV = Pattern.compile(
            "(?i)(password|passwd|pwd|token|secret|api[_-]?key|access[_-]?key|private[_-]?key)\\s*[=:]\\s*\\S+");
    private static final Pattern AUTH_VALUE = Pattern.compile(
            "(?i)authorization\\s*:\\s*\\S+|bearer\\s+[A-Za-z0-9._~+/=-]{8,}");
    private static final Pattern PRIVATE_KEY = Pattern.compile("-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----");
    /** 候选高熵串：base64url 形态、不含斜杠/点（避免误伤路径与域名）。 */
    private static final Pattern HIGH_ENTROPY_WORD = Pattern.compile("[A-Za-z0-9_-]{24,}");

    private final byte[] hmacKey;

    public ActivityRedactor(@Value("${devsim.activity.redact-key:dev-only-redact-key}") String redactKey) {
        this.hmacKey = redactKey.getBytes(StandardCharsets.UTF_8);
    }

    /** 命令脱敏结果：sensitive=true 时 command 为 null，只留 category/argCount/digest。 */
    public record CommandView(boolean sensitive, String command, String category,
                              Integer argCount, String digest) {
    }

    public CommandView redactCommand(String rawCommand) {
        String cleaned = stripControlSequences(rawCommand).trim();
        if (cleaned.isEmpty()) {
            return new CommandView(false, "", null, null, null);
        }
        if (!containsSecret(cleaned)) {
            return new CommandView(false, abbreviate(cleaned), null, null, null);
        }
        String[] parts = cleaned.split("\\s+");
        return new CommandView(true, null, parts[0], parts.length - 1, hmacHex(cleaned));
    }

    /** 任意字符串字段的控制序列剥离（UI/平台事件 payload 通用）。 */
    public String stripControlSequences(String value) {
        return value == null ? null : ANSI.matcher(value).replaceAll("");
    }

    /** payload map 的一层字符串值剥离 ANSI/OSC（嵌套结构当前事件类型用不到）。 */
    public Map<String, Object> sanitizePayload(Map<String, Object> payload) {
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        payload.forEach((k, v) -> out.put(k, v instanceof String s ? stripControlSequences(s) : v));
        return out;
    }

    /** 最终 jsonb 尺寸闸：超限只留截断标记（平台事件 payload 都很小，这是兜底）。 */
    public String capPayloadJson(String json) {
        if (json.getBytes(StandardCharsets.UTF_8).length <= MAX_PAYLOAD_BYTES) {
            return json;
        }
        return "{\"truncated\":true}";
    }

    private boolean containsSecret(String command) {
        if (SECRET_KV.matcher(command).find() || AUTH_VALUE.matcher(command).find()
                || PRIVATE_KEY.matcher(command).find()) {
            return true;
        }
        Matcher m = HIGH_ENTROPY_WORD.matcher(command);
        while (m.find()) {
            if (looksHighEntropy(m.group())) {
                return true;
            }
        }
        return false;
    }

    /** 字母+数字混合的长串视为高熵 token；纯字母路径段/纯数字不算。 */
    private static boolean looksHighEntropy(String token) {
        boolean hasLetter = false;
        boolean hasDigit = false;
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            hasLetter |= Character.isLetter(c);
            hasDigit |= Character.isDigit(c);
        }
        return hasLetter && hasDigit;
    }

    private String hmacHex(String value) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(hmacKey, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(value.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 unavailable", e);
        }
    }

    private static String abbreviate(String command) {
        return command.length() <= MAX_COMMAND_CHARS
                ? command
                : command.substring(0, MAX_COMMAND_CHARS);
    }
}
