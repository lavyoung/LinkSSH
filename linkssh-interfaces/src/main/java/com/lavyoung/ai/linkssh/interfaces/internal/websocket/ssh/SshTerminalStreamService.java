package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshTerminalId;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement.OpenCommand;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement.OpenRejection;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement.OpenResult;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement.Opened;
import com.lavyoung.ai.linkssh.interfaces.CallerSessionValidity;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStream.Attachment;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamRegistry.Reservation;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 统一编排打开、绑定、消息和关闭；流独占运行状态，Execution 独占真实 SSH。
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
@Getter(AccessLevel.PACKAGE)
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public final class SshTerminalStreamService {
    @NonNull
    private final SshTerminalManagement terminals;
    @NonNull
    private final CallerSessionValidity sessions;
    @NonNull
    private final SshTerminalStreamRegistry registry;
    @NonNull
    private final SshTerminalStreamProperties properties;
    @NonNull
    private final AsyncTaskExecutor ioExecutor;
    @NonNull
    private final AsyncTaskExecutor cleanupExecutor;
    @NonNull
    private final SshTerminalClientControlCodec clientCodec;
    @NonNull
    private final SshTerminalServerControlCodec serverCodec;
    @NonNull
    private final SshTerminalCleanupDiagnostics diagnostics;
    private volatile boolean running;

    void started() {
        running = true;
    }

    void stopping() {
        running = false;
    }

    /**
     * 预留有限位置再打开 Shell；交付失败只补偿本次真实资源。
     * @param command 可信调用者、父 SSH 连接、尺寸与打开预算
     * @return 已发布终端或沿用 Execution 的业务拒绝
     * @throws InterruptedException 中断，恢复标记后传播
     */
    public OpenResult open(OpenCommand command) throws InterruptedException {
        Objects.requireNonNull(command, "Terminal open command must not be null");
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException("Terminal open interrupted");
        if (!running) return OpenRejection.SESSION_NOT_AVAILABLE;
        long started = System.nanoTime();
        long budget = positiveNanos(command.timeout());
        requireActive(command.callerSessionId());
        SshTerminalStream stream = new SshTerminalStream(this,
            new Reservation(UUID.randomUUID(), command.callerSessionId(), command.sessionId()));
        if (!registry.add(stream)) return OpenRejection.CAPACITY_EXCEEDED;
        OpenResult result;
        try {
            long remaining = budget - (System.nanoTime() - started);
            if (remaining <= 0) throw new IllegalStateException("Terminal open budget exhausted");
            result = Objects.requireNonNull(terminals.open(new OpenCommand(command.callerSessionId(), command.sessionId(),
                command.size(), Duration.ofNanos(remaining))));
        } catch (InterruptedException | RuntimeException | Error failure) {
            stream.openFailed();
            if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
            throw failure;
        }
        if (!(result instanceof Opened opened)) {
            stream.openFailed();
            return result;
        }
        if (!command.sessionId().equals(opened.sessionId())) {
            stream.openFailed();
            throw new IllegalStateException("Execution returned an unrelated terminal");
        }
        boolean deliverable = !registry.isStopping() && running && System.nanoTime() - started < budget
            && !Thread.currentThread().isInterrupted();
        if (!stream.publish(opened, deliverable)) {
            stream.close(false);
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException("Terminal delivery interrupted");
            return OpenRejection.SESSION_NOT_AVAILABLE;
        }
        try {
            if (!running || registry.isStopping() || System.nanoTime() - started >= budget) {
                stream.hide();
                stream.close(false);
                return OpenRejection.SESSION_NOT_AVAILABLE;
            }
            requireActive(command.callerSessionId());
            return opened;
        } catch (RuntimeException | Error failure) {
            stream.hide();
            stream.close(false);
            throw failure;
        }
    }

    Optional<Attachment> beginAttach(UUID caller, SshTerminalId terminal) {
        Objects.requireNonNull(terminal, "Terminal id must not be null");
        requireActive(caller);
        return registry.find(caller, terminal).flatMap(SshTerminalStream::beginAttach);
    }

    boolean abortAttach(Attachment attachment) {
        Objects.requireNonNull(attachment, "Terminal attachment must not be null");
        return registry.find(attachment.reservation()).map(stream -> stream.abortAttach(attachment)).orElse(false);
    }

    boolean attach(Attachment attachment, WebSocketSession socket) {
        Objects.requireNonNull(attachment, "Terminal attachment must not be null");
        Objects.requireNonNull(socket, "WebSocket session must not be null");
        requireActive(attachment.reservation().callerSessionId());
        return registry.find(attachment.reservation()).map(stream -> stream.attach(attachment, socket)).orElse(false);
    }

    void message(Attachment attachment, WebSocketSession socket, WebSocketMessage<?> message) {
        SshTerminalStream stream = current(attachment, socket);
        requireActive(attachment.reservation().callerSessionId());
        if (!message.isLast()) throw new IllegalArgumentException("Partial terminal message");
        if (message instanceof BinaryMessage binary) {
            stream.input(SshTerminalBinaryCodec.decode(binary.getPayload(), SshTerminalBinaryCodec.Kind.INPUT));
        } else if (message instanceof TextMessage text) {
            stream.control(clientCodec.decode(text.getPayload()));
        } else {
            throw new IllegalArgumentException("Unsupported terminal message");
        }
    }

    void connectionClosed(Attachment attachment, WebSocketSession socket) {
        Objects.requireNonNull(attachment, "Terminal attachment must not be null");
        Objects.requireNonNull(socket, "WebSocket session must not be null");
        registry.find(attachment.reservation()).ifPresent(stream -> stream.connectionClosed(attachment, socket));
    }

    void failed(Attachment attachment, WebSocketSession socket, Throwable failure) {
        Objects.requireNonNull(failure, "Terminal failure must not be null");
        registry.find(attachment.reservation()).filter(stream -> stream.owns(attachment, socket))
            .ifPresent(stream -> stream.failed(failure));
    }

    private SshTerminalStream current(Attachment attachment, WebSocketSession socket) {
        Objects.requireNonNull(attachment, "Terminal attachment must not be null");
        Objects.requireNonNull(socket, "WebSocket session must not be null");
        return registry.find(attachment.reservation()).filter(stream -> stream.owns(attachment, socket))
            .orElseThrow(() -> new IllegalArgumentException("Terminal connection is unavailable"));
    }

    /**
     * 请求同一轮关闭并按当前调用方预算等待，不取消共享结果。
     * @param caller 可信认证会话
     * @param terminal 目标终端
     * @param timeout 当前调用方的有限等待预算
     * @return 只有安全 errorId 的结果，异常已经在清理边界记录
     * @throws InterruptedException 等待中断，恢复标记后传播
     * @throws TimeoutException 当前调用方预算耗尽，不代表清理已停止
     */
    public CloseResult close(UUID caller, SshTerminalId terminal, Duration timeout)
        throws InterruptedException, TimeoutException {
        long nanos = positiveNanos(timeout);
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException("Terminal close interrupted");
        Optional<SshTerminalStream> stream = registry.find(caller, terminal);
        if (stream.isEmpty()) return new CloseResult(null);
        try {
            return stream.orElseThrow().close(true).get(nanos, TimeUnit.NANOSECONDS);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw failure;
        } catch (ExecutionException failure) {
            throw new IllegalStateException("Invalid terminal close completion", failure.getCause());
        }
    }

    void check() {
        for (SshTerminalStream stream : registry.snapshot()) {
            try {
                stream.check();
            } catch (RuntimeException | Error failure) {
                stream.failed(failure);
            }
        }
    }

    void stop() {
        registry.stopAdmission();
        List<CompletableFuture<CloseResult>> waiting = registry.snapshot().stream()
            .map(stream -> stream.close(true)).toList();
        try {
            CompletableFuture.allOf(waiting.toArray(CompletableFuture<?>[]::new))
                .get(properties.shutdownTimeout().toNanos(), TimeUnit.NANOSECONDS);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException failure) {
            // 下方按实际未释放的登记报告一次，不取消仍在运行的清理。
        }
        if (registry.size() != 0) diagnostics.shutdownIncomplete(registry.size(), 0);
    }

    void requireActive(UUID caller) {
        if (!sessions.isActive(Objects.requireNonNull(caller)))
            throw new SecurityException("Caller session is inactive");
    }

    static void preserveFailure(Throwable failure, Throwable extra) {
        Throwable preferred = mergeFailure(failure, extra);
        if (preferred instanceof Error fatal) throw fatal;
        if (preferred != failure && preferred instanceof RuntimeException runtime) throw runtime;
    }

    /**
     * 共享故障合并规则，严重错误优先，原始原因仍保留。
     */
    static Throwable mergeFailure(@Nullable Throwable failure, Throwable extra) {
        if (failure == null || failure == extra) return extra;
        if (extra.getCause() == failure) return extra;
        if (extra instanceof Error && !(failure instanceof Error)) {
            extra.addSuppressed(failure);
            return extra;
        }
        failure.addSuppressed(extra);
        return failure;
    }

    static long positiveNanos(Duration duration) {
        long value = Objects.requireNonNull(duration).toNanos();
        if (value <= 0) throw new IllegalArgumentException("Terminal duration must be positive");
        return value;
    }

    /**
     * 已完成本轮关闭的安全结果；无 errorId 表示资源确认已释放。
     * @param errorId 已记录清理故障的关联标识，为空时成功
     * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
     * @version 0.1.0
     */
    public record CloseResult(@Nullable UUID errorId) {
    }
}
