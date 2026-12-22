package com.lavyoung.ai.linkssh.execution.internal.application.port.outbound;

import com.lavyoung.ai.linkssh.execution.SshSessionId;
import com.lavyoung.ai.linkssh.execution.SshTerminalData;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement;
import com.lavyoung.ai.linkssh.execution.SshTerminalSize;

import java.time.Duration;
import java.util.Optional;

/**
 * 定义 Execution 访问 SSH Shell/PTY 通道的出站边界。
 *
 * <p>应用层先验证父连接归属并预留终端额度，再调用本端口。该端口复用
 * 已认证连接，不重新登录，不解析凭据，不向外暴露 MINA 类型。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public interface SshTerminalPort {

    /**
     * 在指定的现有 SSH 连接上打开一个带 PTY 的 Shell 通道。
     *
     * <p>成功返回即将句柄清理责任交给应用层；应用层注册失败时须关闭句柄。
     * 返回前失败由适配器回收候选通道、缓冲和任务，不能留下无主资源。</p>
     *
     * <p>父连接断开、替换与通道打开必须协调。不能仅查询 CONNECTED 后
     * 再无保护地使用旧连接；若打开期间父连接已不可用或被替换，关闭候选
     * 通道并返回空结果。父连接后续关闭时，适配器须终止子通道及相关任务，
     * 缓冲和结束状态按读取契约有界保留或清理。</p>
     *
     * @param sessionId 应用层已经完成归属校验的父 SSH 连接标识
     * @param size      初始终端字符尺寸
     * @param timeout   正数打开等待预算
     * @return 新通道句柄；父连接不存在、未认证或已经失效时为空
     * @throws NullPointerException     当任一参数为空时抛出
     * @throws IllegalArgumentException 当等待预算不是正数时抛出
     * @throws InterruptedException     等待被中断时传播，候选资源仍须清理
     * @throws RuntimeException         网络或通道技术故障时保留诊断原因
     */
    Optional<Channel> open(SshSessionId sessionId, SshTerminalSize size, Duration timeout) throws InterruptedException;

    /**
     * 一个已打开的终端通道资源，只在 Execution 内部使用。
     *
     * <p>应用层将它绑定到终端标识及可信调用者，每次调用前验证归属。
     * 不把句柄传给 Controller、前端或 Agent。实现遵守公开门面的数据所有权
     * 和结果语义，不另建一套重复的输入输出 DTO。</p>
     */
    interface Channel {
        /**
         * 将一块原始输入完整交给底层通道，或明确拒绝且不写入任何字节。
         *
         * <p>借用 data 至方法结束，不保留正文；同通道写入串行化。
         * 部分提交结果不确定时终止本通道，不自动重放输入。</p>
         *
         * @param data    调用方保持打开且最终负责清理的输入块
         * @param timeout 正数写入等待预算
         * @return 沿用公开门面的写入结果
         * @throws NullPointerException     当任一参数为空时抛出
         * @throws IllegalArgumentException 当等待预算不是正数时抛出
         * @throws IllegalStateException    当输入块已关闭时抛出
         * @throws InterruptedException     等待被中断时传播，必要清理仍须完成
         * @throws RuntimeException         技术故障时保留诊断原因
         */
        SshTerminalManagement.WriteResult write(SshTerminalData data, Duration timeout) throws InterruptedException;

        /**
         * 按字节位置确认已消费内容，并返回仍未确认的连续输出。
         *
         * <p>返回块所有权交给调用方，关闭副本不推进确认位置。无界缓存、
         * 静默丢弃和将技术故障伪装成正常 EOF 都不符合本端口约定。</p>
         *
         * @param offset   从 0 开始的下一字节位置，同时确认此前内容已消费
         * @param maxBytes 本次最大输出字节数，范围为 1 至 SshTerminalData.MAX_BYTES
         * @param timeout  没有输出时的正数等待预算
         * @return 沿用公开门面的输出块、空闲、结束或拒绝结果
         * @throws NullPointerException     当等待预算为空时抛出
         * @throws IllegalArgumentException 当位置、字节上限或等待预算非法时抛出
         * @throws InterruptedException     等待被中断时传播，不暗中消费未确认字节
         * @throws RuntimeException         技术故障时保留诊断原因
         */
        SshTerminalManagement.ReadResult read(long offset, int maxBytes, Duration timeout) throws InterruptedException;

        /**
         * 在同一通道上提交新的字符尺寸，不重新创建 Shell。
         *
         * @param size    新终端字符尺寸
         * @param timeout 正数操作等待预算
         * @return 沿用公开门面的尺寸调整结果
         * @throws NullPointerException     当任一参数为空时抛出
         * @throws IllegalArgumentException 当等待预算不是正数时抛出
         * @throws InterruptedException     等待被中断时传播
         * @throws RuntimeException         技术故障时保留诊断原因
         */
        SshTerminalManagement.ResizeResult resize(SshTerminalSize size, Duration timeout) throws InterruptedException;

        /**
         * 释放当前终端通道、相关任务和缓存，保留父 SSH 连接。
         *
         * <p>重复调用幂等。主动关闭后不继续交付缓存；正常输出结束后的
         * 尾部消费由 read 处理。不得因中断跳过资源回收，也不能保证撤销
         * 远端已经执行的操作。</p>
         *
         * @param timeout 正数关闭等待预算
         * @throws NullPointerException     当等待预算为空时抛出
         * @throws IllegalArgumentException 当等待预算不是正数时抛出
         * @throws InterruptedException     等待被中断时传播，资源仍须回收
         * @throws RuntimeException         无法完成资源清理时保留诊断原因
         */
        void close(Duration timeout) throws InterruptedException;
    }
}
