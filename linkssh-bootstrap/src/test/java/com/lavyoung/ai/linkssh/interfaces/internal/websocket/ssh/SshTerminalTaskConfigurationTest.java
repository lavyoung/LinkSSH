package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.SmartLifecycle;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证实际任务装配的虚拟线程、有界并发、调度隔离及关闭阶段可用性。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
class SshTerminalTaskConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withInitializer(new ConfigDataApplicationContextInitializer())
        .withUserConfiguration(SshTerminalTaskConfiguration.class)
        .withPropertyValues("spring.profiles.active=desktop-local");

    @Test
    void defaultsCreateNamedSharedResourcesWithoutSchedulingTasks() {
        runner.run(context -> {
            assertThat(context).hasNotFailed()
                .hasSingleBean(ThreadPoolTaskExecutor.class)
                .hasSingleBean(ThreadPoolTaskScheduler.class);
            ThreadPoolTaskExecutor executor = context.getBean("sshTerminalCleanupExecutor", ThreadPoolTaskExecutor.class);
            ThreadPoolTaskScheduler scheduler = context.getBean("sshTerminalTaskScheduler", ThreadPoolTaskScheduler.class);
            assertSame(executor, context.getBean(ThreadPoolTaskExecutor.class));
            assertSame(scheduler, context.getBean(ThreadPoolTaskScheduler.class));
            assertEquals(0, executor.getCorePoolSize());
            assertEquals(32, executor.getMaxPoolSize());
            assertEquals(0, executor.getQueueCapacity());
            assertInstanceOf(SynchronousQueue.class, executor.getThreadPoolExecutor().getQueue());
            assertEquals(0, executor.getActiveCount());
            assertEquals(1, scheduler.getScheduledThreadPoolExecutor().getCorePoolSize());
            assertTrue(scheduler.getScheduledThreadPoolExecutor().getQueue().isEmpty());
            assertTrue(scheduler.getScheduledThreadPoolExecutor().getRemoveOnCancelPolicy());
            assertFalse(scheduler.getScheduledThreadPoolExecutor().getContinueExistingPeriodicTasksAfterShutdownPolicy());
            assertFalse(scheduler.getScheduledThreadPoolExecutor().getExecuteExistingDelayedTasksAfterShutdownPolicy());
        });
    }

    @Test
    void cleanupUsesVirtualThreadsAndChecksUseTheirOwnPlatformThread() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            ThreadPoolTaskExecutor executor = context.getBean("sshTerminalCleanupExecutor", ThreadPoolTaskExecutor.class);
            ThreadPoolTaskScheduler scheduler = context.getBean("sshTerminalTaskScheduler", ThreadPoolTaskScheduler.class);
            Future<Boolean> cleanup = executor.submit(() -> Thread.currentThread().isVirtual()
                && Thread.currentThread().getName().startsWith("ssh-terminal-cleanup-"));
            assertTrue(cleanup.get(3, TimeUnit.SECONDS));
            CompletableFuture<Boolean> check = new CompletableFuture<>();
            scheduler.schedule(() -> check.complete(!Thread.currentThread().isVirtual()
                && Thread.currentThread().getName().startsWith("ssh-terminal-check-")), Instant.now());
            assertTrue(check.get(3, TimeUnit.SECONDS));
        });
    }

    @Test
    void saturatedCleanupRejectsWithoutBlockingTheCallerOrRunningOnIt() {
        runner.withPropertyValues("linkssh.ssh.terminal.max-terminals=2").run(context -> {
            assertThat(context).hasNotFailed();
            ThreadPoolTaskExecutor executor = context.getBean("sshTerminalCleanupExecutor", ThreadPoolTaskExecutor.class);
            ThreadPoolTaskScheduler scheduler = context.getBean("sshTerminalTaskScheduler", ThreadPoolTaskScheduler.class);
            CountDownLatch entered = new CountDownLatch(2);
            CountDownLatch release = new CountDownLatch(1);
            Callable<Boolean> blocking = () -> {
                entered.countDown();
                assertTrue(release.await(5, TimeUnit.SECONDS));
                return Thread.currentThread().isVirtual();
            };
            Future<Boolean> first = executor.submit(blocking);
            Future<Boolean> second = executor.submit(blocking);
            try {
                assertTrue(entered.await(3, TimeUnit.SECONDS));
                AtomicBoolean unexpectedExecution = new AtomicBoolean();
                assertTimeoutPreemptively(Duration.ofSeconds(1), () ->
                    assertThrows(RejectedExecutionException.class,
                        () -> executor.submit(() -> unexpectedExecution.set(true))));
                assertFalse(unexpectedExecution.get());
                assertEquals(0, executor.getQueueSize());
                assertEquals(2, executor.getActiveCount());
                CompletableFuture<Boolean> stillChecking = new CompletableFuture<>();
                scheduler.schedule(() -> stillChecking.complete(true), Instant.now());
                assertTrue(stillChecking.get(3, TimeUnit.SECONDS));
            } finally {
                release.countDown();
            }
            assertTrue(first.get(3, TimeUnit.SECONDS));
            assertTrue(second.get(3, TimeUnit.SECONDS));
            await().atMost(3, TimeUnit.SECONDS).until(() -> executor.getActiveCount() == 0);
            assertTrue(executor.submit(() -> Thread.currentThread().isVirtual()).get(3, TimeUnit.SECONDS));
        });
    }

    @Test
    void cancellingFutureDoesNotReleaseCapacityUntilTheWorkerExits() {
        runner.withPropertyValues("linkssh.ssh.terminal.max-terminals=1").run(context -> {
            assertThat(context).hasNotFailed();
            ThreadPoolTaskExecutor executor = context.getBean("sshTerminalCleanupExecutor", ThreadPoolTaskExecutor.class);
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            CountDownLatch exited = new CountDownLatch(1);
            Future<Void> task = executor.submit(() -> {
                entered.countDown();
                try {
                    assertTrue(release.await(5, TimeUnit.SECONDS));
                    return null;
                } finally {
                    exited.countDown();
                }
            });
            try {
                assertTrue(entered.await(3, TimeUnit.SECONDS));
                assertTrue(task.cancel(false));
                assertTrue(task.isDone());
                assertEquals(1, exited.getCount());
                assertEquals(1, executor.getActiveCount());
                assertThrows(RejectedExecutionException.class, () -> executor.submit(() -> {
                }));
            } finally {
                release.countDown();
            }
            assertTrue(exited.await(3, TimeUnit.SECONDS));
            await().atMost(3, TimeUnit.SECONDS).until(() -> executor.getActiveCount() == 0);
            executor.submit(() -> {
            }).get(3, TimeUnit.SECONDS);
        });
    }

    @Test
    void cancellingDelayedAndPeriodicTasksRemovesTheirQueueEntries() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            ThreadPoolTaskScheduler scheduler = context.getBean("sshTerminalTaskScheduler", ThreadPoolTaskScheduler.class);
            Instant tomorrow = Instant.now().plus(Duration.ofDays(1));
            AtomicBoolean ran = new AtomicBoolean();
            ScheduledFuture<?> delayed = scheduler.schedule(() -> ran.set(true), tomorrow);
            ScheduledFuture<?> periodic = scheduler.scheduleWithFixedDelay(() -> ran.set(true), tomorrow, Duration.ofSeconds(1));
            assertEquals(2, scheduler.getScheduledThreadPoolExecutor().getQueue().size());
            assertTrue(delayed.cancel(false));
            assertTrue(periodic.cancel(false));
            await().atMost(3, TimeUnit.SECONDS).until(() -> scheduler.getScheduledThreadPoolExecutor().getQueue().isEmpty());
            assertFalse(ran.get());
        });
    }

    @Test
    void closingTheContainerShutsDownBothResourcesAndRejectsLaterSubmissions() {
        AtomicReference<ThreadPoolTaskExecutor> executor = new AtomicReference<>();
        AtomicReference<ThreadPoolTaskScheduler> scheduler = new AtomicReference<>();
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            executor.set(context.getBean("sshTerminalCleanupExecutor", ThreadPoolTaskExecutor.class));
            scheduler.set(context.getBean("sshTerminalTaskScheduler", ThreadPoolTaskScheduler.class));
            executor.get().submit(() -> {
            }).get(3, TimeUnit.SECONDS);
        });
        assertTrue(executor.get().getThreadPoolExecutor().isShutdown());
        assertTrue(scheduler.get().getScheduledThreadPoolExecutor().isShutdown());
        assertThrows(RejectedExecutionException.class, () -> executor.get().submit(() -> {
        }));
        assertThrows(RejectedExecutionException.class, () -> scheduler.get().schedule(() -> {
        }, Instant.now()));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    void nonPositiveCapacityFailsStartup(int capacity) {
        runner.withPropertyValues("linkssh.ssh.terminal.max-terminals=" + capacity)
            .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void inactiveDesktopProfileRequiresNoCapacityAndCreatesNoResources() {
        new ApplicationContextRunner().withUserConfiguration(SshTerminalTaskConfiguration.class)
            .run(context -> assertThat(context).hasNotFailed()
                .doesNotHaveBean(ThreadPoolTaskExecutor.class)
                .doesNotHaveBean(ThreadPoolTaskScheduler.class));
    }

    @Test
    void aHigherPhaseOwnerCanStillUseCleanupAndSchedulerDuringContextShutdown() {
        AtomicReference<ThreadPoolTaskExecutor> executor = new AtomicReference<>();
        AtomicReference<ThreadPoolTaskScheduler> scheduler = new AtomicReference<>();
        AtomicBoolean cleaned = new AtomicBoolean();
        runner.withBean("ownerProbe", OwnerProbe.class, () -> new OwnerProbe(executor, scheduler, cleaned))
            .run(context -> {
                assertThat(context).hasNotFailed();
                executor.set(context.getBean("sshTerminalCleanupExecutor", ThreadPoolTaskExecutor.class));
                scheduler.set(context.getBean("sshTerminalTaskScheduler", ThreadPoolTaskScheduler.class));
            });
        assertTrue(cleaned.get());
    }

    /**
     * 模拟先于清理执行器停止的流所有者，不替代真实流服务的联合停机验收。
     */
    private static final class OwnerProbe implements SmartLifecycle {

        private final AtomicReference<ThreadPoolTaskExecutor> executor;
        private final AtomicReference<ThreadPoolTaskScheduler> scheduler;
        private final AtomicBoolean cleaned;
        private boolean running;

        private OwnerProbe(AtomicReference<ThreadPoolTaskExecutor> executor,
                           AtomicReference<ThreadPoolTaskScheduler> scheduler, AtomicBoolean cleaned) {
            this.executor = executor;
            this.scheduler = scheduler;
            this.cleaned = cleaned;
        }

        @Override
        public void start() {
            running = true;
        }

        @Override
        public void stop() {
            try {
                if (scheduler.get().getScheduledThreadPoolExecutor().isShutdown()) {
                    return;
                }
                cleaned.set(executor.get().submit(() -> Thread.currentThread().isVirtual())
                    .get(3, TimeUnit.SECONDS));
            } catch (Exception failure) {
                throw new IllegalStateException("Shutdown probe failed", failure);
            } finally {
                running = false;
            }
        }

        @Override
        public int getPhase() {
            return 100;
        }

        @Override
        public boolean isRunning() {
            return running;
        }
    }
}
