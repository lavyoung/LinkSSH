package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshTerminalSize;
import com.lavyoung.ai.linkssh.interfaces.internal.protocol.UuidText;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalClientControl.OutputAck;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalClientControl.Pong;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalClientControl.Resize;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.json.JsonMapper;

import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 严格解码客户端终端控制消息，不执行 SSH 或流状态操作。
 *
 * <p>只接收完整的 WebSocket 文本消息。从注入的 JsonMapper 派生只读 reader，
 * 复用基础配置，并固定协议要求，不修改基础 Mapper。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
final class SshTerminalClientControlCodec {

    /**
     * 位置仅接受规范的 ASCII 十进制字符串，最多 19 位。
     */
    private static final Pattern DECIMAL_POSITION = Pattern.compile("0|[1-9][0-9]{0,18}");

    /**
     * 每种消息允许且必须提供的全部字段。
     */
    private static final Set<String> ACK_FIELDS = Set.of("type", "nextOffset");
    private static final Set<String> RESIZE_FIELDS = Set.of("type", "columns", "rows");
    private static final Set<String> PONG_FIELDS = Set.of("type", "nonce");

    /**
     * 继承应用配置并启用协议严格检查的不可变读取器。
     */
    private final ObjectReader reader;

    /**
     * 从应用提供的 Mapper 派生协议读取器。
     *
     * @param json Spring 装配提供的共享 JsonMapper
     * @throws NullPointerException Mapper 为空
     */
    SshTerminalClientControlCodec(JsonMapper json) {
        reader = Objects.requireNonNull(json, "JsonMapper must not be null").reader().with(StreamReadFeature.STRICT_DUPLICATE_DETECTION).with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    /**
     * 将一个完整文本消息转换为类型明确的入站控制消息。
     *
     * @param message WebSocket 提供的完整 JSON
     * @return 已通过格式及字段校验的客户端控制消息
     * @throws NullPointerException     消息为空引用
     * @throws IllegalArgumentException 编码、大小、JSON、字段或字段值非法
     */
    SshTerminalClientControl decode(String message) {
        SshTerminalControlProtocol.requireMessageText(message);

        JsonNode root;
        try {
            root = reader.readTree(message);
        } catch (JacksonException failure) {
            // 后续协议边界不得回显或直接记录原始解析异常。
            throw new IllegalArgumentException("Invalid terminal control JSON", failure);
        }

        if (root == null || !root.isObject()) {
            throw new IllegalArgumentException("Terminal control must be a JSON object");
        }

        return switch (requiredText(root, "type")) {
            case "OUTPUT_ACK" -> {
                requireFields(root, ACK_FIELDS);
                yield new OutputAck(readPosition(root));
            }
            case "RESIZE" -> {
                requireFields(root, RESIZE_FIELDS);
                yield new Resize(new SshTerminalSize(requiredInteger(root, "columns"), requiredInteger(root, "rows")));
            }
            case "PONG" -> {
                requireFields(root, PONG_FIELDS);
                yield new Pong(readNonce(root));
            }
            default -> throw new IllegalArgumentException("Unsupported client control type");
        };
    }

    /**
     * 同时拒绝未知字段与遗漏字段。
     */
    private static void requireFields(JsonNode root, Set<String> expected) {
        if (!Set.copyOf(root.propertyNames()).equals(expected)) {
            throw new IllegalArgumentException("Invalid terminal control fields");
        }
    }

    /**
     * 只接收真实 JSON 字符串。
     */
    private static String requiredText(JsonNode root, String name) {
        JsonNode field = root.get(name);

        if (field == null || !field.isString()) {
            throw new IllegalArgumentException("Terminal control field must be a string");
        }

        return field.asString();
    }

    /**
     * 尺寸只接收 int 范围内的 JSON 整数，上下界交给尺寸值对象。
     */
    private static int requiredInteger(JsonNode root, String name) {
        JsonNode field = root.get(name);

        if (field == null || !field.isIntegralNumber() || !field.canConvertToInt()) {
            throw new IllegalArgumentException("Terminal size field must be an integer");
        }

        return field.intValue();
    }

    /**
     * 检查规范十进制格式与 long 范围，保留完整整数精度。
     */
    private static long readPosition(JsonNode root) {
        String value = requiredText(root, "nextOffset");

        if (!DECIMAL_POSITION.matcher(value).matches()) {
            throw new IllegalArgumentException("Invalid terminal output offset format");
        }

        try {
            return Long.parseLong(value);
        } catch (NumberFormatException failure) {
            throw new IllegalArgumentException("Terminal output offset is out of range", failure);
        }
    }

    /**
     * 复用 UUID 解析，在心跳协议边界额外要求小写规范形式。
     */
    private static UUID readNonce(JsonNode root) {
        String value = requiredText(root, "nonce");
        UUID nonce = UuidText.parseCanonical(value);

        if (!nonce.toString().equals(value)) {
            throw new IllegalArgumentException("Noncanonical terminal heartbeat nonce");
        }

        return nonce;
    }
}
