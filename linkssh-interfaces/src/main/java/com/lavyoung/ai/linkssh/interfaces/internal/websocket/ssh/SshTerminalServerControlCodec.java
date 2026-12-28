package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalServerControl.*;
import tools.jackson.core.JacksonException;
import tools.jackson.core.json.JsonWriteFeature;
import tools.jackson.databind.ObjectWriter;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.util.Objects;

/**
 * 将服务端终端事件编码为控制 JSON，不负责发送或更改流状态。
 *
 * <p>从共享 Mapper 派生不可变 writer，按固定字段构建每次调用独占的 JSON 对象。
 * 序号与位置显式编码为字符串，不直接序列化内部 record。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
final class SshTerminalServerControlCodec {

    /**
     * 复用应用提供的节点工厂，每次编码创建独立节点。
     */
    private final JsonNodeFactory nodes;

    /**
     * 协议输出配置，不修改基础 Mapper。
     */
    private final ObjectWriter writer;

    /**
     * 创建服务端事件编码器。
     *
     * @param json Spring 装配提供的共享 Mapper
     * @throws NullPointerException Mapper 为空
     */
    SshTerminalServerControlCodec(JsonMapper json) {
        Objects.requireNonNull(json, "JsonMapper must not be null");

        nodes = json.getNodeFactory();
        writer = json.writer().without(SerializationFeature.INDENT_OUTPUT).without(SerializationFeature.WRAP_ROOT_VALUE).without(JsonWriteFeature.WRITE_NUMBERS_AS_STRINGS);
    }

    /**
     * 将已经由流服务确认的事实转换为完整 JSON 文本。
     *
     * @param message 服务端控制消息
     * @return 通过共用文本限制的完整控制 JSON
     * @throws NullPointerException     消息为空
     * @throws IllegalStateException    JSON 序列化失败，保留原始 cause
     * @throws IllegalArgumentException 生成文本违反控制消息约束
     */
    String encode(SshTerminalServerControl message) {
        Objects.requireNonNull(message, "Server control must not be null");
        ObjectNode root = nodes.objectNode();

        switch (message) {
            case Ready ready -> {
                root.put("type", "READY");
                root.put("connectionId", ready.connectionId().toString());
            }
            case InputWritten written -> {
                root.put("type", "INPUT_WRITTEN");
                root.put("sequence", Long.toString(written.sequence()));
            }
            case Resized resized -> {
                root.put("type", "RESIZED");
                root.put("columns", resized.size().columns());
                root.put("rows", resized.size().rows());
            }
            case Ping ping -> {
                root.put("type", "PING");
                root.put("nonce", ping.nonce().toString());
            }
            case End end -> {
                root.put("type", "END");
                root.put("nextOffset", Long.toString(end.nextOffset()));
            }
            case Failure failure -> {
                root.put("type", "ERROR");
                root.put("code", failure.reason().code());

                if (failure.errorId() != null) {
                    root.put("errorId", failure.errorId().toString());
                }
            }
        }

        String text;
        try {
            text = writer.writeValueAsString(root);
        } catch (JacksonException failure) {
            throw new IllegalStateException("Terminal control serialization failed", failure);
        }

        SshTerminalControlProtocol.requireMessageText(text);
        return text;
    }
}
