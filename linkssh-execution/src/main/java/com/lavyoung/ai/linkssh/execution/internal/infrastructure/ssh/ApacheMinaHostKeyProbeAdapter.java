package com.lavyoung.ai.linkssh.execution.internal.infrastructure.ssh;

import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshHostKeyProbePort;
import com.lavyoung.ai.linkssh.host.SshEndpoint;
import com.lavyoung.ai.linkssh.host.SshHostKeyFingerprint;
import org.apache.sshd.client.SshClient;
import org.apache.sshd.common.config.keys.KeyUtils;
import org.apache.sshd.common.digest.BuiltinDigests;
import org.apache.sshd.common.session.Session;
import org.apache.sshd.common.session.SessionListener;

import java.io.IOException;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.*;

/**
 * 使用 Apache MINA SSHD 探测服务器主机公钥。
 *
 * <p>每次探测使用独立客户端。取得公钥后立即拒绝服务器密钥，
 * 不调用用户认证、不读取凭据，也不注册业务会话。</p>
 *
 * <p>虚拟线程隔离可能阻塞的网络操作，并发容量在资源清理完成后释放。
 * 调用方超时或中断会取消任务，不无限等待后台网络操作。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
final class ApacheMinaHostKeyProbeAdapter implements SshHostKeyProbePort {

    /**
     * 单次探测允许的最长调用等待时间。
     */
    private static final Duration MAX_TIMEOUT = Duration.ofSeconds(30);

    /**
     * 限制同时运行或仍在清理中的探测任务。
     */
    private final Semaphore slots;

    /**
     * 使用默认四个并发名额创建探测适配器。
     */
    ApacheMinaHostKeyProbeAdapter() {
        this(4);
    }

    /**
     * 使用指定容量创建探测适配器。
     *
     * @param maximumConcurrentProbes 最大并发探测数量
     * @throws IllegalArgumentException 当容量不为正数时抛出
     */
    ApacheMinaHostKeyProbeAdapter(int maximumConcurrentProbes) {
        if (maximumConcurrentProbes < 1) {
            throw new IllegalArgumentException("Maximum concurrent probes must be positive");
        }
        this.slots = new Semaphore(maximumConcurrentProbes);
    }

    @Override
    public Observation probe(SshEndpoint endpoint, Duration timeout) throws InterruptedException {
        Objects.requireNonNull(endpoint, "SSH endpoint must not be null");
        Objects.requireNonNull(timeout, "Probe timeout must not be null");
        if (timeout.isZero() || timeout.isNegative() || timeout.compareTo(MAX_TIMEOUT) > 0) {
            throw new IllegalArgumentException("Probe timeout must be positive and at most 30 seconds");
        }

        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedException("Host key probe was interrupted before starting");
        }

        if (!slots.tryAcquire()) {
            throw new ProbeException(Failure.CAPACITY_EXCEEDED, null);
        }
        FutureTask<Observation> task = new FutureTask<>(() -> observe(endpoint));
        try {
            Thread.ofVirtual()
                .name("linkssh-host-key-probe")
                .start(() -> {
                    try {
                        task.run();
                    } finally {
                        slots.release();
                    }
                });
        } catch (RuntimeException | Error t) {
            slots.release();
            throw t;
        }

        try {
            return task.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            throw new ProbeException(Failure.TIMEOUT, e);
        } catch (ExecutionException executionException) {
            Throwable cause = executionException.getCause();
            if (cause instanceof InterruptedException interrupted) {
                throw interrupted;
            }
            if (cause instanceof Error fatal) {
                throw fatal;
            }
            throw classify(cause);
        } finally {
            task.cancel(true);
        }
    }

    /**
     * 在独立任务中获取公钥并清理客户端。
     *
     * @param endpoint 本次探测目标
     * @return 未经用户信任确认的公钥信息
     * @throws Exception 当网络、协议或资源清理失败时传播
     */
    private Observation observe(SshEndpoint endpoint) throws Exception {
        CompletableFuture<Observation> observed = new CompletableFuture<>();
        try (SshClient client = ApacheMinaSshClientFactory.create()) {
            client.setServerKeyVerifier(((session, address, key) -> {
                try {
                    observed.complete(new Observation(
                        endpoint,
                        KeyUtils.getKeyType(key),
                        new SshHostKeyFingerprint(KeyUtils.getFingerPrint(BuiltinDigests.sha256, key))
                    ));
                } catch (RuntimeException e) {
                    observed.completeExceptionally(e);
                }

                // 观察到公钥不代表信任，始终拒绝继续本次握手。
                return false;
            }));

            client.addSessionListener(new SessionListener() {
                @Override
                public void sessionException(Session session, Throwable t) {
                    observed.completeExceptionally(t);
                }

                @Override
                public void sessionClosed(Session session) {
                    observed.completeExceptionally(new IOException("SSH probe closed before observing a host key"));
                }
            });

            client.start();

            client
                .connect(endpoint.username(), endpoint.hostname(), endpoint.port())
                .addListener(future -> {
                    Throwable failure = future.getException();
                    if (failure != null) {
                        observed.completeExceptionally(failure);
                    }
                });

            return observed.get();
        }
    }

    /**
     * 复用既有网络异常识别，不复制底层异常判断。
     *
     * @param cause 原始内部原因
     * @return 保留原因且顶层消息安全的探测异常
     */
    private static ProbeException classify(Throwable cause) {
        Failure failure = switch (SshConnectionFailureClassifier.classifyConnection(cause)) {
            case CONNECTION_TIMEOUT -> Failure.TIMEOUT;
            case HOST_UNREACHABLE -> Failure.UNREACHABLE;
            default -> Failure.UNEXPECTED;
        };

        return new ProbeException(failure, cause);
    }

}
