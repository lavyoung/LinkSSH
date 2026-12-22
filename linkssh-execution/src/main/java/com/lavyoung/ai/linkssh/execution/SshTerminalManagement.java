package com.lavyoung.ai.linkssh.execution;

import java.time.Duration;
import java.util.Objects;
import java.util.UUID;

/**
 * 提供人工交互终端的生命周期用例，不暴露底层 SSH 会话或通道。
 *
 * <p>调用者身份必须来自可信认证入口。实现须校验 SSH 连接和终端的归属，
 * 不能把知道资源 UUID 当作授权。同一 SSH 连接首期只允许一个活动终端，
 * 重复打开不隐式关闭已有终端。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public interface SshTerminalManagement {

    /**
     * 在当前调用者有权操作的已认证 SSH 连接上打开 Shell/PTY。
     *
     * <p>终端标识由后端生成。仅在通道打开成功、完成归属绑定且已注册后返回
     * Opened；创建中遇到超时、中断或故障须回收候选资源，不替换已有终端。</p>
     *
     * @param command 可信调用者、父连接、初始尺寸和打开等待预算
     * @return 已打开终端，或不包含底层细节的正常业务拒绝
     * @throws NullPointerException 当命令为空时抛出
     * @throws InterruptedException 等待被中断时传播，由边界恢复中断标记
     * @throws RuntimeException     技术故障时保留诊断原因，不伪装为正常业务拒绝
     */
    OpenResult open(OpenCommand command) throws InterruptedException;

    /**
     * 将一块原始按键字节写入当前调用者有权操作的终端。
     *
     * <p>不追加换行，不解释控制序列，不按整行执行命令。同一终端的写入
     * 必须串行化，不允许两个数据块交错；输入顺序由调用方按事件顺序提交。</p>
     *
     * <p>data 仅在调用期间借用，调用方须保持它打开且不能并发关闭，返回或
     * 抛出异常后由调用方关闭。本实现不保留该对象，自己创建的临时副本须清理。
     * WRITTEN 仅表示整块数据已交给底层通道，不表示远端已执行或执行成功。</p>
     *
     * <p>INPUT_BUSY 只能在本块尚未写入任何字节时返回。已经开始写入后发生
     * 超时、中断或技术故障，若不能确认完整提交，必须使该终端停止接受输入并
     * 释放通道；不得伪报成功或自动重放，父 SSH 连接可以保留。</p>
     *
     * @param callerSessionId 可信认证入口提供的调用者会话身份
     * @param terminalId      目标终端标识，不作为授权凭证
     * @param data            本次输入的有界原始字节，不得记录正文
     * @param timeout         正数等待预算，覆盖本次写入等待
     * @return 完整写入，或明确未写入的业务拒绝
     * @throws NullPointerException     当任一参数为空时抛出
     * @throws IllegalArgumentException 当等待预算不是正数时抛出
     * @throws IllegalStateException    当数据块已关闭时抛出
     * @throws InterruptedException     等待被中断时传播，已开始写入的通道仍须清理
     * @throws RuntimeException         技术故障时保留诊断原因，不提供可自动重试保证
     */
    WriteResult write(UUID callerSessionId, SshTerminalId terminalId, SshTerminalData data, Duration timeout)
        throws InterruptedException;

    /**
     * 从指定字节位置读取当前调用者有权操作的终端输出。
     *
     * <p>首次从 0 读取。消费方处理完 Output 后才提交其 nextOffset；本次
     * offset 同时确认此前的字节已消费，实现才可清理这些字节。相同位置可
     * 重读尚未确认的内容，不能在返回输出时立即删除它。</p>
     *
     * <p>先校验身份与位置，再确认消费。位置不得后退到已释放范围，也不得
     * 越过此前已交付范围。同一终端首期只支持一个顺序消费方，并发读取返回
     * READ_BUSY，不推进确认位置。输出缓存必须有界，不能依赖无限留存重读。</p>
     *
     * <p>成功返回 Output 时，其数据块所有权交给调用方，调用方使用后关闭。
     * 正常 EOF 必须等缓存尾部已消费才返回；技术故障保留诊断原因并传播，
     * 不能伪装成正常 EOF。此契约不指定 HTTP 轮询或 WebSocket。</p>
     *
     * @param callerSessionId 可信认证入口提供的调用者会话身份
     * @param terminalId      目标终端标识
     * @param offset          下一字节位置，从 0 开始，不是字符数量
     * @param maxBytes        本次最多返回的字节数，范围为 1 至 SshTerminalData.MAX_BYTES
     * @param timeout         正数等待预算，没有新输出时最多等待此时间
     * @return 输出块、暂时无数据、正常结束或明确拒绝
     * @throws NullPointerException     当身份、终端标识或等待预算为空时抛出
     * @throws IllegalArgumentException 当位置为负、块上限越界或等待预算不是正数时抛出
     * @throws InterruptedException     等待被中断时传播，不暗中消费未确认字节
     * @throws RuntimeException         技术故障时保留诊断原因，不伪报正常结束
     */
    ReadResult read(UUID callerSessionId, SshTerminalId terminalId, long offset, int maxBytes, Duration timeout)
        throws InterruptedException;

    /**
     * 调整归属于当前调用者的终端字符尺寸。
     *
     * <p>只有 resize 请求被底层通道接受后才返回 RESIZED；这不保证远端应用
     * 已完成重绘。相同尺寸可以重复提交，不重新打开终端。</p>
     *
     * @param callerSessionId 可信认证入口提供的调用者会话标识
     * @param terminalId      待调整的终端标识
     * @param size            新字符尺寸
     * @param timeout         正数等待预算，覆盖本次操作等待
     * @return 尺寸请求已接受，或终端不可访问
     * @throws NullPointerException     当任一参数为空时抛出
     * @throws IllegalArgumentException 当等待预算不是正数时抛出
     * @throws InterruptedException     等待被中断时传播
     * @throws RuntimeException         技术故障时保留诊断原因
     */
    ResizeResult resize(UUID callerSessionId, SshTerminalId terminalId, SshTerminalSize size, Duration timeout) throws InterruptedException;

    /**
     * 关闭归属于当前调用者的终端，保留父 SSH 连接。
     *
     * <p>不存在、已关闭或不属于当前调用者时幂等返回，不泄露其他调用者资源。
     * 关闭仅表示释放通道及本地资源，不保证撤销远端已执行的操作。</p>
     *
     * @param callerSessionId 可信认证入口提供的调用者会话标识
     * @param terminalId      待关闭的终端标识
     * @param timeout         正数关闭等待预算
     * @throws NullPointerException     当任一参数为空时抛出
     * @throws IllegalArgumentException 当等待预算不是正数时抛出
     * @throws InterruptedException     等待被中断时传播，资源清理仍须完成
     * @throws RuntimeException         无法完成资源释放时传播技术故障，不伪报成功
     */
    void close(UUID callerSessionId, SshTerminalId terminalId, Duration timeout) throws InterruptedException;

    /**
     * 打开终端所需的最小信息，不包含地址、密码或命令正文。
     *
     * @param callerSessionId 可信入口提供的身份标识，不是客户端自报身份
     * @param sessionId       已完成认证的父 SSH 连接
     * @param size            初始字符尺寸
     * @param timeout         正数打开等待预算
     */
    record OpenCommand(UUID callerSessionId, SshSessionId sessionId, SshTerminalSize size, Duration timeout) {
        /**
         * 创建完整的打开命令。
         *
         * @throws NullPointerException     当任一参数为空时抛出
         * @throws IllegalArgumentException 当等待预算不是正数时抛出
         */
        public OpenCommand {
            Objects.requireNonNull(callerSessionId, "Caller session id must not be null");
            Objects.requireNonNull(sessionId, "SSH session id must not be null");
            Objects.requireNonNull(size, "SSH terminal size must not be null");
            Objects.requireNonNull(timeout, "Terminal open timeout must not be null");

            if (timeout.isZero() || timeout.isNegative()) {
                throw new IllegalArgumentException("Terminal open timeout must be positive");
            }
        }

        /**
         * 避免普通对象日志暴露调用者标识。
         *
         * @return 不包含身份及资源标识的固定描述
         */
        @Override
        public String toString() {
            return "OpenCommand[redacted]";
        }
    }

    /**
     * 打开终端的互斥结果，不用布尔值和可空字段拼装成功或失败。
     */
    sealed interface OpenResult permits Opened, OpenRejection {

    }

    /**
     * 表示后端已注册可用终端，不表示已经收到远端 Shell 提示符。
     *
     * @param terminalId 新终端标识
     * @param sessionId  承载终端的 SSH 连接标识
     * @param size       通道打开时采用的字符尺寸
     */
    record Opened(SshTerminalId terminalId, SshSessionId sessionId, SshTerminalSize size) implements OpenResult {
        /**
         * 创建完整的终端打开结果。
         *
         * @throws NullPointerException 当任一参数为空时抛出
         */
        public Opened {
            Objects.requireNonNull(terminalId, "SSH terminal id must not be null");
            Objects.requireNonNull(sessionId, "SSH session id must not be null");
            Objects.requireNonNull(size, "SSH terminal size must not be null");
        }
    }

    /**
     * 正常业务拒绝；网络、通道打开异常不丢弃原因后塞入此枚举。
     */
    enum OpenRejection implements OpenResult {

        /**
         * 父连接不存在、未认证或不属于当前调用者，统一为不可访问。
         */
        SESSION_NOT_AVAILABLE,

        /**
         * 当前调用者的父连接已有活动终端或打开操作正在进行。
         */
        ALREADY_OPEN,

        /**
         * 当前终端资源额度已满，不隐式驱逐已有终端。
         */
        CAPACITY_EXCEEDED
    }

    /**
     * 尺寸调整的正常业务结果。
     */
    enum ResizeResult {

        /**
         * 底层已接受请求，包括保持相同尺寸。
         */
        RESIZED,

        /**
         * 终端不存在、已结束或不属于当前调用者，统一为不可访问。
         */
        TERMINAL_NOT_AVAILABLE
    }

    /**
     * 写入的正常结果，业务拒绝必须保证本块没有写入任何字节。
     */
    enum WriteResult {

        /**
         * 整块数据已交给底层通道，不表示远端命令完成。
         */
        WRITTEN,

        /**
         * 终端不存在、已结束或不属于当前调用者，未写入本块数据。
         */
        TERMINAL_NOT_AVAILABLE,

        /**
         * 终端已有写入正在执行或输入容量已满，本块完全未被接收。
         */
        INPUT_BUSY
    }

    /**
     * 输出读取的互斥结果，空闲、结束和不可访问不能由空数组混合表达。
     */
    sealed interface ReadResult permits Output, ReadState {

    }

    /**
     * 一段连续输出字节，范围为 [offset, nextOffset)。
     *
     * <p>构造成功后接管 data，其他组件不得并发关闭；读取调用方使用完毕须
     * 关闭本结果。构造失败不接管数据，仍由原持有者清理。</p>
     *
     * @param offset     本块起始字节位置
     * @param nextOffset 本块之后的字节位置，差值必须等于数据长度
     * @param data       非空且未关闭的数据块，不包含任何传输层类型
     */
    record Output(long offset, long nextOffset, SshTerminalData data) implements ReadResult, AutoCloseable {

        /**
         * 校验连续字节区间与数据长度一致。
         *
         * @throws NullPointerException     当数据块为空时抛出
         * @throws IllegalStateException    当数据块已关闭时抛出
         * @throws IllegalArgumentException 当位置非法或区间与数据长度不符时抛出
         */
        public Output {
            Objects.requireNonNull(data, "Terminal output data must not be null");

            int length = data.size();

            if (offset < 0 || nextOffset <= offset || nextOffset - offset != length) {
                throw new IllegalArgumentException("Terminal output range does not match data length");
            }
        }

        @Override
        public void close() {
            data.close();
        }

        /**
         * 避免通用对象日志尝试展开终端输出。
         *
         * @return 不含正文的固定说明
         */
        @Override
        public String toString() {
            return "Output[redacted]";
        }
    }

    /**
     * 不携带输出字节的正常读取结果。
     */
    enum ReadState implements ReadResult {

        /**
         * 等待预算内没有新输出，终端仍可能继续产生数据。
         */
        IDLE,

        /**
         * 输出流正常结束且此前输出均已消费，不代表命令退出码为零。
         */
        END_OF_STREAM,

        /**
         * 终端不存在或不属于当前调用者，不推进消费位置。
         */
        TERMINAL_NOT_AVAILABLE,

        /**
         * 请求位置已释放或超出可确认范围，不能静默跳过输出继续显示。
         */
        OFFSET_NOT_AVAILABLE,

        /**
         * 已有读取正在执行，本次未读取且未推进消费位置。
         */
        READ_BUSY
    }
}
