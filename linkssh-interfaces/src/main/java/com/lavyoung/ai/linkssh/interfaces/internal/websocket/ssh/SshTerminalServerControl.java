package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshTerminalSize;
import org.jspecify.annotations.Nullable;

import java.util.Objects;
import java.util.UUID;

/**
 * 表达服务端发送的终端控制事件。
 *
 * <p>消息由可信流服务创建，Codec 负责转换为 JSON。
 * 构造消息不执行网络发送，不代表客户端已经收到或消费。
 * 错误消息只包含受控码和允许的关联标识。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
sealed interface SshTerminalServerControl permits
    SshTerminalServerControl.Ready,
    SshTerminalServerControl.InputWritten,
    SshTerminalServerControl.Resized,
    SshTerminalServerControl.Ping,
    SshTerminalServerControl.End,
    SshTerminalServerControl.Failure {

    /**
     * 通知客户端当前数据连接已经完成绑定，可以按窗口规则发送输入。
     *
     * @param connectionId 服务端生成的本次数据连接标识，不是认证凭证
     * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
     * @version 0.1.0
     */
    record Ready(UUID connectionId) implements SshTerminalServerControl {

        /**
         * 保存已经完成绑定的数据连接标识。
         *
         * @throws NullPointerException 连接标识为空
         */
        public Ready {
            Objects.requireNonNull(connectionId, "Connection id must not be null");
        }
    }

    /**
     * 确认一块输入已完整交给 SSH 通道，不保证远端命令执行完成。
     *
     * @param sequence 本次成功写入的输入序号，从一开始
     * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
     * @version 0.1.0
     */
    record InputWritten(long sequence) implements SshTerminalServerControl {

        /**
         * 创建输入写入确认。
         *
         * @throws IllegalArgumentException 输入序号不是正数
         */
        public InputWritten {
            if (sequence < 1) {
                throw new IllegalArgumentException("Written input sequence must be positive");
            }
        }
    }

    /**
     * 确认底层通道已接受指定字符尺寸，不保证远端应用完成重绘。
     *
     * @param size 底层实际接受的尺寸
     * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
     * @version 0.1.0
     */
    record Resized(SshTerminalSize size) implements SshTerminalServerControl {

        /**
         * 保存底层已接受的字符尺寸。
         *
         * @throws NullPointerException 尺寸为空
         */
        public Resized {
            Objects.requireNonNull(size, "Accepted terminal size must not be null");
        }
    }

    /**
     * 发起一次应用层心跳，要求客户端在当前连接原样回应 nonce。
     *
     * @param nonce 服务端生成的本次心跳标识
     * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
     * @version 0.1.0
     */
    record Ping(UUID nonce) implements SshTerminalServerControl {

        /**
         * 保存本次心跳的关联标识。
         *
         * @throws NullPointerException 心跳标识为空
         */
        public Ping {
            Objects.requireNonNull(nonce, "Heartbeat nonce must not be null");
        }
    }

    /**
     * 通知终端输出正常结束，并标明最终确认消费的字节位置。
     *
     * <p>仅在取得正常 EOF 且尾部确认完成后创建。
     * SSH 故障、网络断开或清理失败不得伪装为正常结束。</p>
     *
     * @param nextOffset 已确认消费的输出结束位置，无输出时为零
     * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
     * @version 0.1.0
     */
    record End(long nextOffset) implements SshTerminalServerControl {

        /**
         * 保存最终已确认消费的字节位置。
         *
         * @throws IllegalArgumentException 结束位置为负数
         */
        public End {
            if (nextOffset < 0) {
                throw new IllegalArgumentException("Terminal end offset must not be negative");
            }
        }
    }

    /**
     * ERROR 消息允许公开的稳定码，不根据枚举名称派生协议值。
     *
     * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
     * @version 0.1.0
     */
    enum FailureCode {

        /**
         * 消息格式、方向或序列违反终端协议。
         */
        PROTOCOL_VIOLATION("TERMINAL.PROTOCOL_VIOLATION", false),

        /**
         * 无法继续当前终端流的非预期技术故障。
         */
        UNEXPECTED_FAILURE("TERMINAL.UNEXPECTED_FAILURE", true);

        /**
         * 客户端用于文案映射的稳定协议码。
         */
        private final String code;

        /**
         * 构造公共错误前是否必须取得已记录诊断的关联标识。
         */
        private final boolean requiresDiagnostic;

        FailureCode(String code, boolean requiresDiagnostic) {
            this.code = code;
            this.requiresDiagnostic = requiresDiagnostic;
        }

        /**
         * @return 显式定义的稳定错误码
         */
        public String code() {
            return code;
        }
    }

    /**
     * 表达当前终端流的受控失败，不携带原始异常或内部消息。
     *
     * <p>技术故障的 errorId 必须来自实际记录过原始原因的诊断边界。
     * 构造器仅能校验是否缺失，记录一次及故障关联由后续边界测试验证。
     * 此消息只在数据连接仍可写时发送，不代替资源回收和清理失败登记。</p>
     *
     * @param reason  可公开的终端协议错误
     * @param errorId 已记录诊断的关联标识，普通协议违规允许为空
     * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
     * @version 0.1.0
     */
    record Failure(FailureCode reason, @Nullable UUID errorId) implements SshTerminalServerControl {

        /**
         * 校验稳定码及技术故障的诊断关联。
         *
         * @throws NullPointerException 原因缺失，或技术故障未提供诊断标识
         */
        public Failure {
            Objects.requireNonNull(reason, "Terminal failure reason must not be null");

            if (reason.requiresDiagnostic) {
                Objects.requireNonNull(errorId, "Technical failure requires a recorded error id");
            }
        }
    }
}
