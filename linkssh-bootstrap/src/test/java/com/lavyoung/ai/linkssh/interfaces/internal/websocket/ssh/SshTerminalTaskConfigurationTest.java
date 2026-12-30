package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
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

    @ParameterizedTest
    @ValueSource(ints = {1, 3})
    void resourcesAreSharedAndIdleUntilUsed(int capacity) {
        runner.withPropertyValues("linkssh.ssh.terminal.max-terminals=" + capacity).run(context -> {
            assertThat(context).hasNotFailed();
            ThreadPoolTaskExecutor executor = context.getBean("sshTerminalCleanupExecutor", ThreadPoolTaskExecutor.class);
            ThreadPoolTaskExecutor io = context.getBean("sshTerminalIoExecutor", ThreadPoolTaskExecutor.class);
            ThreadPoolTaskScheduler scheduler = context.getBean(ThreadPoolTaskScheduler.class);
            assertSame(executor, context.getBean("sshTerminalCleanupExecutor"));
            assertSame(io, context.getBean("sshTerminalIoExecutor"));
            assertNotSame(io, executor);
            assertEquals(0, executor.getQueueCapacity());
            assertEquals(capacity, executor.getMaxPoolSize());
            assertEquals(0, executor.getActiveCount());
            assertEquals(0, io.getQueueCapacity());
            assertEquals(capacity * 2, io.getMaxPoolSize());
            assertEquals(0, io.getActiveCount());
            assertInstanceOf(SynchronousQueue.class, executor.getThreadPoolExecutor().getQueue());
            assertInstanceOf(SynchronousQueue.class, io.getThreadPoolExecutor().getQueue());
            assertTrue(io.getPhase() < 100 && executor.getPhase() < 100);
            assertTrue(scheduler.getScheduledThreadPoolExecutor().getQueue().isEmpty());
            assertTrue(scheduler.getScheduledThreadPoolExecutor().getRemoveOnCancelPolicy());
            assertTrue(executor.submit(() -> Thread.currentThread().isVirtual()).get(3, TimeUnit.SECONDS));
            assertTrue(io.submit(() -> Thread.currentThread().isVirtual()).get(3, TimeUnit.SECONDS));
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void saturationRejectsWithoutRunningOnTheCallerOrStarvingTheOtherExecutor(boolean io) {
        runner.run(context -> {
            ThreadPoolTaskExecutor executor = context.getBean(
                io ? "sshTerminalIoExecutor" : "sshTerminalCleanupExecutor", ThreadPoolTaskExecutor.class);
            ThreadPoolTaskExecutor other = context.getBean(
                io ? "sshTerminalCleanupExecutor" : "sshTerminalIoExecutor", ThreadPoolTaskExecutor.class);
            CountDownLatch entered = new CountDownLatch(executor.getMaxPoolSize());
            CountDownLatch release = new CountDownLatch(1);
            Callable<Void> occupying = () -> {
                assertTrue(Thread.currentThread().isVirtual());
                entered.countDown();
                assertTrue(release.await(5, TimeUnit.SECONDS));
                return null;
            };
            List<Future<Void>> busy = new ArrayList<>();
            try {
                for (int index = 0; index < executor.getMaxPoolSize(); index++) {
                    busy.add(executor.submit(occupying));
                }
                assertTrue(entered.await(3, TimeUnit.SECONDS));
                assertThrows(RejectedExecutionException.class,
                    () -> executor.execute(() -> fail("Rejected task must not run on caller")));
                assertTrue(other.submit(() -> Thread.currentThread().isVirtual()).get(3, TimeUnit.SECONDS));
            } finally {
                release.countDown();
            }
            for (Future<Void> task : busy) {
                task.get(3, TimeUnit.SECONDS);
            }
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void cancellationDoesNotFreeAWorkerThatIsStillRunning(boolean io) {
        runner.run(context -> {
            ThreadPoolTaskExecutor executor = context.getBean(
                io ? "sshTerminalIoExecutor" : "sshTerminalCleanupExecutor", ThreadPoolTaskExecutor.class);
            CountDownLatch entered = new CountDownLatch(executor.getMaxPoolSize());
            CountDownLatch release = new CountDownLatch(1);
            CountDownLatch exited = new CountDownLatch(executor.getMaxPoolSize());
            Callable<Void> occupying = () -> {
                entered.countDown();
                try {
                    assertTrue(release.await(5, TimeUnit.SECONDS));
                    return null;
                } finally {
                    exited.countDown();
                }
            };
            List<Future<Void>> busy = new ArrayList<>();
            try {
                for (int index = 0; index < executor.getMaxPoolSize(); index++) {
                    busy.add(executor.submit(occupying));
                }
                assertTrue(entered.await(3, TimeUnit.SECONDS));
                assertTrue(busy.getFirst().cancel(false));
                assertTrue(busy.getFirst().isDone());
                assertEquals(executor.getMaxPoolSize(), executor.getActiveCount());
                assertThrows(RejectedExecutionException.class, () -> executor.execute(() -> {
                }));
            } finally {
                release.countDown();
            }
            assertTrue(exited.await(3, TimeUnit.SECONDS));
            for (Future<Void> task : busy) {
                if (!task.isCancelled()) {
                    task.get(3, TimeUnit.SECONDS);
                }
            }
            await().atMost(3, TimeUnit.SECONDS).until(() -> executor.getActiveCount() == 0);
            assertTrue(executor.submit(() -> Thread.currentThread().isVirtual()).get(3, TimeUnit.SECONDS));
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
        AtomicReference<ThreadPoolTaskExecutor> io = new AtomicReference<>();
        AtomicReference<ThreadPoolTaskScheduler> scheduler = new AtomicReference<>();
        runner.run(context -> {
            executor.set(context.getBean("sshTerminalCleanupExecutor", ThreadPoolTaskExecutor.class));
            io.set(context.getBean("sshTerminalIoExecutor", ThreadPoolTaskExecutor.class));
            scheduler.set(context.getBean(ThreadPoolTaskScheduler.class));
        });
        assertTrue(executor.get().getThreadPoolExecutor().isShutdown());
        assertTrue(io.get().getThreadPoolExecutor().isShutdown());
        assertTrue(scheduler.get().getScheduledThreadPoolExecutor().isShutdown());
        assertThrows(RejectedExecutionException.class, () -> executor.get().execute(() -> {
        }));
        assertThrows(RejectedExecutionException.class, () -> io.get().execute(() -> {
        }));
        assertThrows(RejectedExecutionException.class, () -> scheduler.get().schedule(() -> {
        }, Instant.now()));
    }

    @Test
    void inactiveProfileNeedsNoTaskCapacity() {
        new ApplicationContextRunner().withUserConfiguration(SshTerminalTaskConfiguration.class)
            .run(context -> assertThat(context).hasNotFailed().doesNotHaveBean(AsyncTaskExecutor.class));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1, Integer.MAX_VALUE})
    void nonPositiveOrOverflowingCapacityFailsStartup(int capacity) {
        runner.withPropertyValues("linkssh.ssh.terminal.max-terminals=" + capacity).run(context -> {
            assertThat(context).hasFailed();
            Class<? extends RuntimeException> expected = capacity == Integer.MAX_VALUE
                ? ArithmeticException.class : IllegalArgumentException.class;
            assertThat(context.getStartupFailure()).hasRootCauseInstanceOf(expected);
        });
    }
}
