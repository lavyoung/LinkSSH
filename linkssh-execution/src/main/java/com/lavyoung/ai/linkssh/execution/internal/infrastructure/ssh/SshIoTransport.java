package com.lavyoung.ai.linkssh.execution.internal.infrastructure.ssh;


import org.apache.sshd.common.io.IoServiceFactoryFactory;
import org.apache.sshd.mina.MinaServiceFactoryFactory;

/**
 * 为 SSH 客户端和测试服务器提供一致的跨平台网络传输选择。
 *
 * <p>显式使用 MINA，避免依赖 ServiceLoader 的候选顺序或操作系统分支。
 * 每个所有者取得独立工厂，底层 I/O 资源由 SSHD 所有者负责关闭。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
final class SshIoTransport {

    private SshIoTransport() {

    }

    /**
     * 创建独立的 MINA 传输工厂提供者，在客户端或服务器启动前设置。
     *
     * @return 不共享执行器或生命周期状态的新提供者
     */
    static IoServiceFactoryFactory newFactory() {
        return new MinaServiceFactoryFactory();
    }
}
