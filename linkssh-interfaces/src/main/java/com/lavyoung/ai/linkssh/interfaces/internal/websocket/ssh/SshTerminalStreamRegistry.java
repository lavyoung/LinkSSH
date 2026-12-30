package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshSessionId;
import com.lavyoung.ai.linkssh.execution.SshTerminalId;

import java.util.*;

/**
 * 只登记有界运行流，不复制流状态或清理任务表。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
final class SshTerminalStreamRegistry {
    private final int capacity;
    private final Map<UUID, SshTerminalStream> streams = new HashMap<>();
    private boolean stopping;

    SshTerminalStreamRegistry(int capacity) {
        if (capacity <= 0) throw new IllegalArgumentException("Stream capacity must be positive");
        this.capacity = capacity;
    }

    synchronized boolean add(SshTerminalStream stream) {
        if (stopping || streams.size() >= capacity) return false;
        return streams.putIfAbsent(stream.reservation().operationId(), stream) == null;
    }

    synchronized Optional<SshTerminalStream> find(UUID caller, SshTerminalId terminal) {
        Objects.requireNonNull(caller);
        Objects.requireNonNull(terminal);
        return streams.values().stream()
            .filter(stream -> stream.ownedBy(caller, terminal)).findFirst();
    }

    synchronized Optional<SshTerminalStream> find(Reservation reservation) {
        SshTerminalStream stream = streams.get(reservation.operationId());
        return stream != null && stream.reservation() == reservation ? Optional.of(stream) : Optional.empty();
    }

    synchronized void remove(SshTerminalStream stream) {
        streams.remove(stream.reservation().operationId(), stream);
    }

    synchronized List<SshTerminalStream> snapshot() {
        return List.copyOf(streams.values());
    }

    synchronized boolean isStopping() {
        return stopping;
    }

    synchronized void stopAdmission() {
        stopping = true;
    }

    synchronized int size() {
        return streams.size();
    }

    /**
     * 服务端创建的本次操作关联，不作为认证凭证。
     *
     * @param operationId     本次打开操作
     * @param callerSessionId 可信认证会话
     * @param sessionId       父 SSH 连接
     * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
     * @version 0.1.0
     */
    record Reservation(UUID operationId, UUID callerSessionId, SshSessionId sessionId) {
        Reservation {
            Objects.requireNonNull(operationId);
            Objects.requireNonNull(callerSessionId);
            Objects.requireNonNull(sessionId);
        }

        @Override
        public String toString() {
            return "TerminalReservation[redacted]";
        }
    }
}
