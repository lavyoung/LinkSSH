package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshTerminalSize;

import java.util.Objects;
import java.util.UUID;

/**
 * 表达客户端发送给服务端的终端控制消息。
 *
 * <p>JSON Codec 负责类型、字段及线格式校验，本类型维护消息自身的不变量。
 * 当前连接、确认位置及心跳匹配由流服务判断，不携带客户端自报的调用者身份。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
sealed interface SshTerminalClientControl permits SshTerminalClientControl.OutputAck, SshTerminalClientControl.Resize, SshTerminalClientControl.Pong {

    /**
     * 确认 xterm.js 已消费至指定字节位置。
     *
     * <p>位置是当前块的结束位置，不是块序号或字符数。
     * 本类型只检查非负；是否等于已确认位置或在途块结束位置由流服务检查。</p>
     *
     * @param nextOffset 客户端已消费前缀的结束位置，范围为 0 至 Long.MAX_VALUE
     * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
     * @version 0.1.0
     */
    record OutputAck(long nextOffset) implements SshTerminalClientControl {
        /**
         * 创建消费确认，不推进实际输出读取位置。
         *
         * @throws IllegalArgumentException 确认位置为负数
         */
        public OutputAck {
            if (nextOffset < 0) {
                throw new IllegalArgumentException("Output acknowledgement offset must not be negative");
            }
        }
    }

    /**
     * 请求调整终端字符网格。
     *
     * <p>复用打开终端时的尺寸约束，允许流服务合并尚未执行的旧尺寸。
     * 构造消息不代表远端已接受调整，确认由后续 RESIZED 消息表达。</p>
     *
     * @param size 由 Codec 使用 columns 和 rows 构造的合法字符尺寸
     * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
     * @version 0.1.0
     */
    record Resize(SshTerminalSize size) implements SshTerminalClientControl {
        /**
         * 保存已校验尺寸，不执行 SSH 调整。
         *
         * @throws NullPointerException 尺寸为空
         */
        public Resize {
            Objects.requireNonNull(size, "Terminal resize size must not be null");
        }
    }

    /**
     * 回应服务端在当前连接发出的应用层心跳。
     *
     * <p>标识来自对应 PING。流服务须复核当前连接、待回应标识与有效期。
     * 收到任意 PONG 不能直接延长心跳期限，此标识也不作为认证凭证。</p>
     *
     * @param nonce 原样返回的心跳标识，不是认证令牌
     * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
     * @version 0.1.0
     */
    record Pong(UUID nonce) implements SshTerminalClientControl {
        /**
         * 创建心跳响应，匹配检查由流服务完成。
         *
         * @throws NullPointerException 心跳标识为空
         */
        public Pong {
            Objects.requireNonNull(nonce, "Heartbeat nonce must not be null");
        }
    }
}
