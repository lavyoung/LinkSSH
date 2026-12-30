package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshTerminalData;
import com.lavyoung.ai.linkssh.execution.SshTerminalId;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement.*;
import com.lavyoung.ai.linkssh.execution.SshTerminalSize;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamRegistry.Reservation;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamService.CloseResult;
import org.jspecify.annotations.Nullable;
import org.springframework.web.socket.*;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;

import java.io.IOException;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 独占一条终端流的连接、两个实际循环、在途字节与本轮关闭结果。
 *
 * <p>短状态转换使用本对象监视器；SSH、网络发送和执行器提交均在锁外。
 * Future 取消不代表主体退出。终端输出只有消费 ACK 后才推进 read(offset)。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
final class SshTerminalStream {
    /**
     * 协议控制消息的突发额度，不与终端正文块大小混用。
     */
    private static final int CONTROL_BURST = 100;
    private static final long CONTROL_TOKEN_NANOS = TimeUnit.SECONDS.toNanos(1) / CONTROL_BURST;
    /**
     * Spring 发送装饰器的字节上限，超限终止，不丢弃。
     */
    private static final int SEND_BUFFER_BYTES = 64 * 1024;
    private final SshTerminalStreamService owner;
    private final Reservation reservation;
    /**
     * 两个方向共用同一串行发送入口；READY 完成后才释放输入循环。
     */
    private final ReentrantLock sending = new ReentrantLock();
    private final CountDownLatch tasksStarted = new CountDownLatch(2);
    private final CountDownLatch readySent = new CountDownLatch(1);
    private @Nullable Opened opened;
    private @Nullable Attachment attachment;
    private @Nullable WebSocketSession rawSocket;
    private @Nullable WebSocketSession socket;
    private @Nullable Task inputTask;
    private @Nullable Task outputTask;
    /**
     * 一个在途输入块和一个可合并尺寸；序号保留已接受操作的先后关系。
     */
    private SshTerminalBinaryCodec.@Nullable Frame pendingInput;
    private @Nullable SshTerminalSize pendingSize;
    private long inputOrder;
    private long sizeOrder;
    private long operationOrder;
    private long acceptedInput;
    private boolean inputBusy;
    private long inputReceivedAt;
    /**
     * 已消费位置与当前输出末位置分开保存，收到 ACK 前不推进下一次 read。
     */
    private long confirmedOutput;
    private long outputEnd;
    private long outputStartedAt;
    private boolean outputPending;
    private long openedAt;
    private long lastPingAt;
    private long pongStartedAt;
    private @Nullable UUID pendingPong;
    /**
     * published 区分客户端可见的终端和仅等待补偿的晚到终端。
     */
    private boolean accepting;
    private boolean openFinished;
    private boolean published;
    private boolean networkClosed;
    private boolean closing;
    private boolean cleanupSubmitted;
    private boolean submissionRejectionRecorded;
    private boolean closed;
    /**
     * 清理失败保留原始证据和登记；显式关闭或停机才能开始新一轮。
     */
    private @Nullable Throwable cleanupFailure;
    private boolean failureRecorded;
    private int controlTokens = CONTROL_BURST;
    private long controlRefilledAt;
    private @Nullable CompletableFuture<CloseResult> closeResult;
    private CloseStatus closeStatus = CloseStatus.NORMAL;

    SshTerminalStream(SshTerminalStreamService owner, Reservation reservation) {
        this.owner = Objects.requireNonNull(owner, "Stream owner must not be null");
        this.reservation = Objects.requireNonNull(reservation, "Reservation must not be null");
    }

    Reservation reservation() {
        return reservation;
    }

    synchronized boolean ownedBy(UUID caller, SshTerminalId terminal) {
        return published && opened != null && !closed && reservation.callerSessionId().equals(caller)
            && opened.terminalId().equals(terminal);
    }

    boolean publish(Opened result, boolean visible) {
        boolean publish;
        synchronized (this) {
            if (!reservation.sessionId().equals(result.sessionId()) || opened != null) {
                throw new IllegalStateException("Invalid terminal publication");
            }
            opened = result;
            openFinished = true;
            openedAt = System.nanoTime();
            published = visible && !closing;
            publish = published;
        }
        if (!publish) submitCleanup();
        return publish;
    }

    synchronized void hide() {
        published = false;
    }

    void openFailed() {
        CompletableFuture<CloseResult> result;
        synchronized (this) {
            openFinished = true;
            closed = true;
            result = closeResult;
        }
        owner.getRegistry().remove(this);
        if (result != null) result.complete(new CloseResult(null));
    }

    synchronized Optional<Attachment> beginAttach() {
        if (!published || closing || closed || opened == null || attachment != null
            || System.nanoTime() - openedAt >= properties().attachTimeout().toNanos()) return Optional.empty();
        attachment = new Attachment(reservation, opened.terminalId(), UUID.randomUUID());
        return Optional.of(attachment);
    }

    synchronized boolean abortAttach(Attachment candidate) {
        if (attachment != candidate || rawSocket != null || closing) return false;
        attachment = null;
        return true;
    }

    boolean attach(Attachment candidate, WebSocketSession session) {
        if (!session.isOpen()) return false;
        synchronized (this) {
            if (attachment != candidate || rawSocket != null || closing || closed
                || System.nanoTime() - openedAt >= properties().attachTimeout().toNanos()) return false;
            rawSocket = session;
            session.setTextMessageSizeLimit(SshTerminalControlProtocol.MAX_MESSAGE_BYTES);
            session.setBinaryMessageSizeLimit(SshTerminalBinaryCodec.MAX_MESSAGE_BYTES);
            socket = new ConcurrentWebSocketSessionDecorator(session,
                Math.toIntExact(properties().sendTimeout().toMillis()), SEND_BUFFER_BYTES,
                ConcurrentWebSocketSessionDecorator.OverflowStrategy.TERMINATE);
            lastPingAt = System.nanoTime();
            controlRefilledAt = lastPingAt;
            inputTask = new Task(this::inputLoop);
            outputTask = new Task(this::outputLoop);
        }
        try {
            submit(inputTask);
            submit(outputTask);
            return true;
        } catch (RuntimeException | Error failure) {
            failed(failure);
            return false;
        }
    }

    private void submit(Task task) {
        synchronized (this) {
            if (closing) {
                task.exited.countDown();
                return;
            }
            task.submitted = true;
        }
        try {
            owner.getIoExecutor().execute(task);
        } catch (RuntimeException | Error failure) {
            synchronized (this) {
                if (!task.entered) task.exited.countDown();
            }
            throw failure;
        }
    }

    synchronized boolean owns(Attachment candidate, WebSocketSession session) {
        return attachment == candidate && rawSocket == session && !closed;
    }

    void connectionClosed(Attachment candidate, WebSocketSession session) {
        synchronized (this) {
            if (attachment != candidate) return;
            if (rawSocket == null) {
                abortAttach(candidate);
                return;
            }
            if (rawSocket != session) return;
            networkClosed = true;
            notifyAll();
        }
        close(false);
    }

    /**
     * 成功登记后接管正文；任何拒绝都关闭尚未交给输入任务的数据副本。
     */
    void input(SshTerminalBinaryCodec.Frame frame) {
        boolean accepted = false;
        try {
            synchronized (this) {
                requireRunning();
                if (!accepting || inputBusy || acceptedInput == Long.MAX_VALUE
                    || frame.position() != acceptedInput + 1)
                    throw new IllegalArgumentException("Invalid terminal input sequence");
                inputOrder = Math.incrementExact(operationOrder);
                operationOrder = inputOrder;
                acceptedInput = frame.position();
                inputReceivedAt = System.nanoTime();
                inputBusy = true;
                pendingInput = frame;
                accepted = true;
                notifyAll();
            }
        } finally {
            if (!accepted) frame.close();
        }
    }

    synchronized void control(SshTerminalClientControl message) {
        requireRunning();
        if (!accepting) throw new IllegalArgumentException("Terminal is not ready");
        long now = System.nanoTime();
        long refill = (now - controlRefilledAt) / CONTROL_TOKEN_NANOS;
        if (refill > 0) {
            controlTokens = (int) Math.min(CONTROL_BURST, controlTokens + refill);
            controlRefilledAt = controlTokens == CONTROL_BURST ? now
                : controlRefilledAt + refill * CONTROL_TOKEN_NANOS;
        }
        if (controlTokens == 0) throw new IllegalArgumentException("Terminal control rate exceeded");
        controlTokens--;
        switch (message) {
            case SshTerminalClientControl.OutputAck ack -> {
                if (outputPending && now - outputStartedAt >= properties().ackTimeout().toNanos()) {
                    throw new IllegalArgumentException("Output acknowledgement expired");
                }
                if (ack.nextOffset() == confirmedOutput) return;
                if (!outputPending || ack.nextOffset() != outputEnd)
                    throw new IllegalArgumentException("Invalid output acknowledgement");
                confirmedOutput = ack.nextOffset();
                outputPending = false;
            }
            case SshTerminalClientControl.Resize resize -> {
                if (pendingSize == null) {
                    sizeOrder = Math.incrementExact(operationOrder);
                    operationOrder = sizeOrder;
                }
                pendingSize = resize.size();
            }
            case SshTerminalClientControl.Pong pong -> {
                if (!pong.nonce().equals(pendingPong)
                    || now - pongStartedAt >= properties().pongTimeout().toNanos())
                    throw new IllegalArgumentException("Invalid terminal heartbeat");
                pendingPong = null;
            }
        }
        notifyAll();
    }

    private Void inputLoop() throws Exception {
        if (!readySent.await(properties().attachTimeout().toNanos(), TimeUnit.NANOSECONDS)) {
            throw new TimeoutException("Terminal READY has not completed");
        }
        while (true) {
            SshTerminalBinaryCodec.Frame input;
            SshTerminalSize size;
            long receivedAt;
            synchronized (this) {
                while (!closing && pendingInput == null && pendingSize == null) wait();
                requireRunning();
                boolean takeInput = pendingInput != null && (pendingSize == null || inputOrder < sizeOrder);
                input = takeInput ? pendingInput : null;
                size = takeInput ? null : pendingSize;
                receivedAt = inputReceivedAt;
                if (takeInput) pendingInput = null;
                else pendingSize = null;
            }
            if (input != null) {
                try (input) {
                    owner.requireActive(reservation.callerSessionId());
                    long remaining = properties().writeTimeout().toNanos() - (System.nanoTime() - receivedAt);
                    if (remaining <= 0) throw new TimeoutException("Terminal input budget exhausted");
                    WriteResult result = owner.getTerminals().write(reservation.callerSessionId(), terminal(),
                        input.data(), Duration.ofNanos(remaining));
                    synchronized (this) {
                        requireRunning();
                    }
                    if (result != WriteResult.WRITTEN) throw new IllegalStateException("Terminal input was rejected");
                    synchronized (this) {
                        inputBusy = false;
                    }
                    send(new SshTerminalServerControl.InputWritten(input.position()));
                }
            } else {
                owner.requireActive(reservation.callerSessionId());
                ResizeResult result = owner.getTerminals().resize(reservation.callerSessionId(), terminal(),
                    Objects.requireNonNull(size), properties().writeTimeout());
                synchronized (this) {
                    requireRunning();
                }
                if (result != ResizeResult.RESIZED) throw new IllegalStateException("Terminal resize was rejected");
                send(new SshTerminalServerControl.Resized(size));
            }
        }
    }

    private Void outputLoop() throws Exception {
        if (!tasksStarted.await(properties().attachTimeout().toNanos(), TimeUnit.NANOSECONDS)) {
            throw new TimeoutException("Terminal tasks have not started");
        }
        synchronized (this) {
            requireRunning();
            accepting = true;
        }
        send(new SshTerminalServerControl.Ready(Objects.requireNonNull(attachment).connectionId()));
        readySent.countDown();
        while (true) {
            owner.requireActive(reservation.callerSessionId());
            heartbeat();
            long offset;
            synchronized (this) {
                requireRunning();
                offset = confirmedOutput;
            }
            ReadResult result = owner.getTerminals().read(reservation.callerSessionId(), terminal(), offset,
                SshTerminalData.MAX_BYTES, properties().readTimeout());
            if (!(result instanceof Output)) {
                synchronized (this) {
                    requireRunning();
                }
            }
            if (result instanceof Output output) {
                try (output) {
                    synchronized (this) {
                        requireRunning();
                        if (output.offset() != confirmedOutput)
                            throw new IllegalStateException("Non-contiguous terminal output");
                        outputEnd = output.nextOffset();
                        outputStartedAt = System.nanoTime();
                        outputPending = true;
                    }
                    byte[] bytes = SshTerminalBinaryCodec.encode(SshTerminalBinaryCodec.Kind.OUTPUT,
                        output.offset(), output.data());
                    try {
                        send(new BinaryMessage(bytes));
                    } finally {
                        Arrays.fill(bytes, (byte) 0);
                    }
                    while (true) {
                        heartbeat();
                        synchronized (this) {
                            requireRunning();
                            if (!outputPending) break;
                            long remaining = properties().ackTimeout().toNanos() - (System.nanoTime() - outputStartedAt);
                            if (remaining <= 0) throw new TimeoutException("Terminal output acknowledgement timed out");
                            TimeUnit.NANOSECONDS.timedWait(this, Math.min(remaining, properties().readTimeout().toNanos()));
                        }
                    }
                }
            } else if (result == ReadState.END_OF_STREAM) {
                synchronized (this) {
                    accepting = false;
                }
                send(new SshTerminalServerControl.End(offset));
                close(false);
                return null;
            } else if (result != ReadState.IDLE) {
                throw new IllegalStateException("Terminal output is unavailable");
            }
        }
    }

    private void heartbeat() throws Exception {
        UUID nonce = null;
        synchronized (this) {
            requireRunning();
            long now = System.nanoTime();
            if (pendingPong != null && now - pongStartedAt >= properties().pongTimeout().toNanos()) {
                throw new TimeoutException("Terminal heartbeat expired");
            }
            if (pendingPong == null && now - lastPingAt >= properties().pingInterval().toNanos()) {
                nonce = UUID.randomUUID();
                pendingPong = nonce;
                pongStartedAt = now;
                lastPingAt = now;
            }
        }
        if (nonce != null) send(new SshTerminalServerControl.Ping(nonce));
    }

    private void send(SshTerminalServerControl control) throws Exception {
        send(new TextMessage(owner.getServerCodec().encode(control)));
    }

    private void send(WebSocketMessage<?> message) throws Exception {
        if (!sending.tryLock(properties().sendTimeout().toNanos(), TimeUnit.NANOSECONDS)) {
            throw new TimeoutException("Terminal send is busy");
        }
        try {
            synchronized (this) {
                requireRunning();
            }
            Objects.requireNonNull(socket).sendMessage(message);
        } finally {
            sending.unlock();
        }
    }

    void check() {
        boolean expire;
        synchronized (this) {
            if (closed || cleanupFailure != null) return;
            long now = System.nanoTime();
            expire = opened != null && rawSocket == null && now - openedAt >= properties().attachTimeout().toNanos()
                || outputPending && now - outputStartedAt >= properties().ackTimeout().toNanos()
                || pendingPong != null && now - pongStartedAt >= properties().pongTimeout().toNanos();
        }
        if (expire || !owner.getSessions().isActive(reservation.callerSessionId())) {
            synchronized (this) {
                closeStatus = CloseStatus.POLICY_VIOLATION;
            }
            close(false);
        }
        submitCleanup();
    }

    void failed(Throwable failure) {
        boolean record;
        synchronized (this) {
            record = !failureRecorded;
            failureRecorded = true;
            closeStatus = failure instanceof IllegalArgumentException || failure instanceof SecurityException
                ? CloseStatus.POLICY_VIOLATION : CloseStatus.SERVER_ERROR;
        }
        try {
            if (record) owner.getDiagnostics().recordTransferFailure(failure, reservation);
        } finally {
            close(false);
        }
    }

    CompletableFuture<CloseResult> close(boolean retry) {
        CompletableFuture<CloseResult> result;
        synchronized (this) {
            if (closeResult != null && (!closeResult.isDone() || closed || !retry)) return closeResult;
            closing = true;
            accepting = false;
            cleanupFailure = null;
            cleanupSubmitted = false;
            closeResult = new CompletableFuture<>();
            result = closeResult;
            notifyAll();
        }
        submitCleanup();
        return result;
    }

    private void submitCleanup() {
        synchronized (this) {
            if (!closing || closed || !openFinished || cleanupSubmitted || cleanupFailure != null) return;
            cleanupSubmitted = true;
        }
        try {
            owner.getCleanupExecutor().execute(this::cleanup);
        } catch (RejectedExecutionException rejected) {
            boolean record;
            synchronized (this) {
                cleanupSubmitted = false;
                record = !submissionRejectionRecorded;
                submissionRejectionRecorded = true;
            }
            if (record) owner.getDiagnostics().recordCheckFailure(rejected, reservation, CloseReason.EXPLICIT);
        } catch (RuntimeException | Error failure) {
            finishCleanup(failure);
        }
    }

    private void cleanup() {
        long started = System.nanoTime();
        long budget = properties().shutdownTimeout().toNanos();
        Throwable failure = null;
        SshTerminalBinaryCodec.Frame queued;
        synchronized (this) {
            queued = pendingInput;
            pendingInput = null;
            pendingSize = null;
            notifyAll();
        }
        if (queued != null) queued.close();
        for (Task task : tasks()) task.stop();
        try {
            if (opened != null) owner.getTerminals().close(reservation.callerSessionId(), terminal(),
                Duration.ofNanos(Math.max(1, budget - (System.nanoTime() - started))));
        } catch (Exception | Error raw) {
            failure = raw;
        }
        try {
            if (rawSocket != null && !networkClosed) rawSocket.close(closeStatus);
        } catch (IOException | RuntimeException | Error raw) {
            failure = SshTerminalStreamService.mergeFailure(failure, raw);
        }
        for (Task task : tasks()) {
            try {
                if (task.runner == Thread.currentThread())
                    throw new IllegalStateException("Terminal task cannot await itself");
                if (!task.exited.await(Math.max(0, budget - (System.nanoTime() - started)), TimeUnit.NANOSECONDS)) {
                    throw new TimeoutException("Terminal task has not exited");
                }
            } catch (Exception | Error raw) {
                failure = SshTerminalStreamService.mergeFailure(failure, raw);
            }
        }
        try {
            synchronized (this) {
                while (rawSocket != null && !networkClosed) {
                    long remaining = budget - (System.nanoTime() - started);
                    if (remaining <= 0) throw new TimeoutException("Terminal network close is not confirmed");
                    TimeUnit.NANOSECONDS.timedWait(this, remaining);
                }
            }
        } catch (Exception | Error raw) {
            failure = SshTerminalStreamService.mergeFailure(failure, raw);
        }
        if (containsInterrupt(failure)) Thread.currentThread().interrupt();
        finishCleanup(failure);
    }

    private void finishCleanup(@Nullable Throwable failure) {
        UUID error = failure == null ? null : owner.getDiagnostics().recordAndGenerateErrorId(failure,
            reservation, CloseReason.EXPLICIT);
        CompletableFuture<CloseResult> result;
        synchronized (this) {
            cleanupFailure = failure;
            closed = failure == null;
            result = Objects.requireNonNull(closeResult);
        }
        if (failure == null) owner.getRegistry().remove(this);
        result.complete(new CloseResult(error));
    }

    private static boolean containsInterrupt(@Nullable Throwable failure) {
        return failure instanceof InterruptedException || failure != null
            && Arrays.stream(failure.getSuppressed()).anyMatch(InterruptedException.class::isInstance);
    }

    private synchronized List<Task> tasks() {
        return inputTask == null ? List.of() : List.of(inputTask, Objects.requireNonNull(outputTask));
    }

    private SshTerminalStreamProperties properties() {
        return owner.getProperties();
    }

    private SshTerminalId terminal() {
        return Objects.requireNonNull(opened).terminalId();
    }

    private void requireRunning() {
        if (closing || closed || networkClosed) throw new CancellationException("Terminal transfer is stopping");
    }

    /**
     * 一个实际循环的私有执行引用，只在主体 finally 后确认退出。
     *
     * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
     * @version 0.1.0
     */
    private final class Task extends FutureTask<Void> {
        private final CountDownLatch exited = new CountDownLatch(1);
        private boolean submitted;
        private boolean entered;
        private volatile @Nullable Thread runner;

        private Task(Callable<Void> body) {
            super(() -> {
                try {
                    return body.call();
                } catch (Exception | Error failure) {
                    boolean expected;
                    synchronized (SshTerminalStream.this) {
                        expected = closing && (failure instanceof InterruptedException || failure instanceof CancellationException);
                    }
                    if (!expected) failed(failure);
                    if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
                    throw failure;
                }
            });
        }

        private void stop() {
            synchronized (SshTerminalStream.this) {
                if (!submitted) exited.countDown();
            }
            cancel(true);
        }

        @Override
        public void run() {
            synchronized (SshTerminalStream.this) {
                if (entered || exited.getCount() == 0) return;
                entered = true;
                runner = Thread.currentThread();
                if (closing) cancel(false);
            }
            tasksStarted.countDown();
            try {
                super.run();
            } finally {
                runner = null;
                exited.countDown();
            }
        }
    }

    /**
     * 原始握手候选，连接代次由服务端生成，不能使用等值复制品认领。
     *
     * @param reservation  所属原始操作
     * @param terminalId   已打开终端
     * @param connectionId 当前候选代次
     * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
     * @version 0.1.0
     */
    record Attachment(Reservation reservation, SshTerminalId terminalId, UUID connectionId) {
        Attachment {
            Objects.requireNonNull(reservation);
            Objects.requireNonNull(terminalId);
            Objects.requireNonNull(connectionId);
        }

        @Override
        public String toString() {
            return "TerminalAttachment[redacted]";
        }
    }

    /**
     * 受控诊断原因，沿用既有日志契约。
     *
     * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
     * @version 0.1.0
     */
    enum CloseReason {EXPLICIT, ATTACH_TIMEOUT, CONNECTION_CLOSED, TRANSFER_TERMINATED, SHUTDOWN, OPEN_COMPENSATION}
}
