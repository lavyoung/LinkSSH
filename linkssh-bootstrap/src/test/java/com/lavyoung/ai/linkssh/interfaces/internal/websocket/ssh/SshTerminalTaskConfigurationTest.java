package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证实际 Spring 任务资源的限额、虚拟线程、取消语义及销毁。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
class SshTerminalTaskConfigurationTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withUserConfiguration(SshTerminalTaskConfiguration.class, SshTerminalCleanupDiagnostics.class)
        .withPropertyValues("spring.profiles.active=desktop-local", "linkssh.ssh.terminal.max-terminals=1");

    @Test
    void resourcesAreSharedAndIdleUntilUsed() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            ThreadPoolTaskExecutor executor = context.getBean(ThreadPoolTaskExecutor.class);
            ThreadPoolTaskScheduler scheduler = context.getBean(ThreadPoolTaskScheduler.class);
            assertSame(executor, context.getBean("sshTerminalCleanupExecutor"));
            assertEquals(0, executor.getQueueCapacity());
            assertEquals(1, executor.getMaxPoolSize());
            assertEquals(0, executor.getActiveCount());
            assertInstanceOf(SynchronousQueue.class, executor.getThreadPoolExecutor().getQueue());
            assertTrue(scheduler.getScheduledThreadPoolExecutor().getQueue().isEmpty());
            assertTrue(scheduler.getScheduledThreadPoolExecutor().getRemoveOnCancelPolicy());
            assertTrue(executor.submit(() -> Thread.currentThread().isVirtual()).get(3, TimeUnit.SECONDS));
        });
    }

    @Test
    void saturationRejectsWithoutRunningCleanupOnTheCaller() {
        runner.run(context -> {
            ThreadPoolTaskExecutor executor = context.getBean(ThreadPoolTaskExecutor.class);
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            Future<?> busy = executor.submit(() -> {
                entered.countDown();
                try {
                    release.await();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            });
            try {
                assertTrue(entered.await(3, TimeUnit.SECONDS));
                assertThrows(RejectedExecutionException.class,
                    () -> executor.execute(() -> fail("Rejected task must not run on caller")));
            } finally {
                release.countDown();
            }
            busy.get(3, TimeUnit.SECONDS);
        });
    }

    @Test
    void cancellationDoesNotFreeAWorkerThatIsStillRunning() {
        runner.run(context -> {
            ThreadPoolTaskExecutor executor = context.getBean(ThreadPoolTaskExecutor.class);
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            Future<?> busy = executor.submit(() -> {
                entered.countDown();
                try {
                    release.await();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            });
            try {
                assertTrue(entered.await(3, TimeUnit.SECONDS));
                assertTrue(busy.cancel(false));
                assertTrue(busy.isDone());
                assertEquals(1, executor.getActiveCount());
                assertThrows(RejectedExecutionException.class, () -> executor.execute(() -> {
                }));
            } finally {
                release.countDown();
            }
            await().atMost(3, TimeUnit.SECONDS).until(() -> executor.getActiveCount() == 0);
        });
    }

    @Test
    void cancellingPeriodicCheckRemovesItFromTheSchedulerQueue() {
        runner.run(context -> {
            ThreadPoolTaskScheduler scheduler = context.getBean(ThreadPoolTaskScheduler.class);
            ScheduledFuture<?> periodic = scheduler.scheduleWithFixedDelay(() -> {
                },
                Instant.now().plusSeconds(60), Duration.ofSeconds(1));
            assertFalse(scheduler.getScheduledThreadPoolExecutor().getQueue().isEmpty());
            periodic.cancel(false);
            assertTrue(scheduler.getScheduledThreadPoolExecutor().getQueue().isEmpty());
        });
    }

    @Test
    void closingContextDestroysResourcesAndRejectsNewWork() {
        AtomicReference<ThreadPoolTaskExecutor> executor = new AtomicReference<>();
        AtomicReference<ThreadPoolTaskScheduler> scheduler = new AtomicReference<>();
        runner.run(context -> {
            executor.set(context.getBean(ThreadPoolTaskExecutor.class));
            scheduler.set(context.getBean(ThreadPoolTaskScheduler.class));
        });
        assertTrue(executor.get().getThreadPoolExecutor().isShutdown());
        assertTrue(scheduler.get().getScheduledThreadPoolExecutor().isShutdown());
        assertThrows(RejectedExecutionException.class, () -> executor.get().execute(() -> {
        }));
        assertThrows(RejectedExecutionException.class, () -> scheduler.get().schedule(() -> {
        }, Instant.now()));
    }

    @Test
    void inactiveProfileNeedsNoTaskCapacity() {
        new ApplicationContextRunner().withUserConfiguration(SshTerminalTaskConfiguration.class)
            .run(context -> assertThat(context).hasNotFailed().doesNotHaveBean(AsyncTaskExecutor.class));
    }
}
