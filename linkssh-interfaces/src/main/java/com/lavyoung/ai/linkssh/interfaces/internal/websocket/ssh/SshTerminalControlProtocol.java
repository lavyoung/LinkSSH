package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * 维护终端控制消息收发共用的文本约束，不执行 JSON 解析或网络操作。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
final class SshTerminalControlProtocol {

    /**
     * 单条完整控制消息的 UTF-8 字节上限，分片累计使用同一上限。
     */
    static final int MAX_MESSAGE_BYTES = 4 * 1024;

    /**
     * 检查完整控制文本的编码和字节上限，不截断正文。
     *
     * @param message 待发送或已完整接收的 JSON 文本
     * @throws NullPointerException     消息为空引用
     * @throws IllegalArgumentException 文本为空、超限或包含不可编码的代理字符
     */
    static void requireMessageText(String message) {
        Objects.requireNonNull(message, "Control message must not be null");

        if (message.isEmpty() || message.length() > MAX_MESSAGE_BYTES) {
            throw new IllegalArgumentException("Invalid terminal control message length");
        }

        try {
            int bytes = StandardCharsets.UTF_8.newEncoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .encode(CharBuffer.wrap(message))
                .remaining();
            if (bytes > MAX_MESSAGE_BYTES) {
                throw new IllegalArgumentException("Terminal control message exceeds byte limit");
            }
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException("Invalid terminal control text encoding", e);
        }
    }
}
