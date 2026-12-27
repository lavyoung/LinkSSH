package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

/**
 * 表示单个终端数据流的生命周期状态。
 *
 * <p>描述入站适配层的打开、绑定、交互和清理阶段，
 * 不替代 Execution 对实际终端通道及其归属的管理。</p>
 *
 * <p>状态转换由流生命周期组件统一协调。
 * 本枚举只定义状态语义，不执行网络操作或资源清理，
 * 不使用枚举顺序判断是否允许转换。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
enum SshTerminalStreamState {
    /**
     * 已预留流额度，正在打开实际终端。
     */
    OPENING,

    /**
     * 实际终端已打开，正在有限期限内等待数据连接绑定。
     */
    WAITING_ATTACH,

    /**
     * 一个候选数据连接已独占绑定资格，正在完成握手与再次校验。
     */
    ATTACHING,

    /**
     * 握手及绑定校验通过，数据流进入活动阶段。
     */
    ACTIVE,

    /**
     * 正常输出已结束，尾部消费已确认，正在准备结束通知。
     */
    FINISHING,

    /**
     * 已停止接受新操作，正在关闭资源并等待所属任务退出。
     */
    CLOSING,

    /**
     * 资源与所属任务已确认释放，可以移除登记并归还额度。
     */
    CLOSED,

    /**
     * 清理尚未成功，保留登记、诊断及额度，等待受控再次清理。
     */
    CLEANUP_FAILED
}
