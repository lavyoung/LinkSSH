package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import org.springframework.context.SmartLifecycle;
import org.springframework.scheduling.TaskScheduler;

import java.util.concurrent.ScheduledFuture;

/**
 * 一个周期检查和一个停机入口，清理结果属于各自的流。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
final class SshTerminalStreamLifecycle implements SmartLifecycle {
    private final SshTerminalStreamService streams;
    private final TaskScheduler scheduler;
    private ScheduledFuture<?> periodic;
    private volatile boolean running;
    private boolean stopped;

    SshTerminalStreamLifecycle(SshTerminalStreamService streams, TaskScheduler scheduler) {
        this.streams = streams;
        this.scheduler = scheduler;
    }

    @Override
    public boolean isAutoStartup() {
        return true;
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public int getPhase() {
        return 100;
    }

    @Override
    public synchronized void start() {
        if (stopped) throw new IllegalStateException("Stopped terminal lifecycle cannot restart");
        if (running) return;
        periodic = scheduler.scheduleWithFixedDelay(streams::check, streams.getProperties().checkInterval());
        streams.started();
        running = true;
    }

    @Override
    public synchronized void stop() {
        if (stopped) return;
        stopped = true;
        running = false;
        streams.stopping();
        if (periodic != null) periodic.cancel(false);
        streams.stop();
    }

    @Override
    public void stop(Runnable callback) {
        try {
            stop();
        } finally {
            callback.run();
        }
    }
}
