package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshSessionId;
import com.lavyoung.ai.linkssh.execution.SshTerminalId;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement.OpenCommand;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement.Opened;
import com.lavyoung.ai.linkssh.execution.SshTerminalSize;
import com.lavyoung.ai.linkssh.interfaces.CallerSessionValidity;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStream.Attachment;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStream.CloseReason;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamRegistry.Reservation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.web.socket.WebSocketSession;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * 验证真实 Spring 调度、停机顺序、共享预算、失败额度与迟到打开补偿。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
class SshTerminalStreamLifecycleTest {
    private final WebSocketSession socket = mock(WebSocketSession.class);
    private final SshTerminalManagement terminals = mock(SshTerminalManagement.class);
    private final SshTerminalCleanupDiagnostics diagnostics = spy(new SshTerminalCleanupDiagnostics());
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withInitializer(context -> context.getBeanFactory()
            .setConversionService(ApplicationConversionService.getSharedInstance()))
        .withUserConfiguration(SshTerminalTaskConfiguration.class, SshTerminalStreamConfiguration.class)
        .withBean(SshTerminalManagement.class, () -> terminals)
        .withBean(SshTerminalCleanupDiagnostics.class, () -> diagnostics)
        .withPropertyValues("spring.profiles.active=desktop-local", "linkssh.ssh.terminal.max-terminals=2",
            "linkssh.ssh.terminal.timeouts.close=1s", "linkssh.ssh.terminal.stream.check-interval=10ms",
            "linkssh.ssh.terminal.stream.shutdown-timeout=200ms");

    @Test
    void defaultAssemblyDoesNotAutoStartAndExplicitStartIsIdempotent() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            SshTerminalStreamLifecycle lifecycle = context.getBean(SshTerminalStreamLifecycle.class);
            ThreadPoolTaskScheduler scheduler = context.getBean(ThreadPoolTaskScheduler.class);
            assertFalse(lifecycle.isAutoStartup());
            assertFalse(lifecycle.isRunning());
            assertTrue(scheduler.getScheduledThreadPoolExecutor().getQueue().isEmpty());
            lifecycle.start();
            lifecycle.start();
            assertTrue(lifecycle.isRunning());
            assertTrue(scheduler.getScheduledThreadPoolExecutor().getQueue().size() <= 1);
            lifecycle.stop();
            assertTrue(lifecycle.isShutdownComplete());
            assertFalse(lifecycle.isRunning());
            assertTrue(scheduler.getScheduledThreadPoolExecutor().getQueue().isEmpty());
            assertThrows(IllegalStateException.class, lifecycle::start);
            verifyNoInteractions(terminals);
        });
    }

    @Test
    void periodicChecksCloseExpiredStreamsOnVirtualWorkersAndConsumeResults() {
        runner.run(context -> {
            SshTerminalStreamRegistry registry = context.getBean(SshTerminalStreamRegistry.class);
            Reservation reservation = published(registry, 1);
            SshTerminalCleanupCoordinator cleanup = context.getBean(SshTerminalCleanupCoordinator.class);
            SshTerminalStreamLifecycle lifecycle = context.getBean(SshTerminalStreamLifecycle.class);
            doAnswer(call -> {
                assertTrue(Thread.currentThread().isVirtual());
                assertFalse(Thread.holdsLock(registry));
                return null;
            }).when(terminals).close(eq(reservation.callerSessionId()), any(), any());
            lifecycle.start();
            await().atMost(3, TimeUnit.SECONDS).until(() -> registry.size() == 0 && cleanup.size() == 0);
            verify(terminals).close(eq(reservation.callerSessionId()), any(), any());
            verifyNoMoreInteractions(terminals);
        });
    }

    @Test
    void closeFailureIsRecordedOnceAndFailedResourceStillConsumesCapacity() {
        runner.run(context -> {
            SshTerminalStreamRegistry registry = context.getBean(SshTerminalStreamRegistry.class);
            SshTerminalCleanupCoordinator cleanup = context.getBean(SshTerminalCleanupCoordinator.class);
            Reservation reservation = published(registry, 1);
            RuntimeException raw = new IllegalStateException("Synthetic close failure");
            doThrow(raw).when(terminals).close(any(), any(), any());
            SshTerminalStreamLifecycle lifecycle = context.getBean(SshTerminalStreamLifecycle.class);
            lifecycle.start();
            await().atMost(3, TimeUnit.SECONDS).untilAsserted(() -> {
                verify(diagnostics).recordAndGenerateErrorId(raw, reservation, CloseReason.ATTACH_TIMEOUT);
                assertEquals(0, cleanup.size());
            });
            assertEquals(1, registry.size());
            assertTrue(registry.findAttachTimeoutCandidates().isEmpty());
            lifecycle.check();
            verify(terminals).close(any(), any(), any());
            lifecycle.stop();
            assertFalse(lifecycle.isShutdownComplete());
            verify(terminals, times(2)).close(any(), any(), any());
            assertEquals(1, registry.size());
            verify(diagnostics).shutdownIncomplete(1, 0);
        });
    }

    @Test
    void shutdownIsParallelAndAllWorkersShareOneRemainingBudget() {
        runner.withPropertyValues("linkssh.ssh.terminal.stream.shutdown-timeout=2s").run(context -> {
            SshTerminalStreamRegistry registry = context.getBean(SshTerminalStreamRegistry.class);
            published(registry, Long.MAX_VALUE);
            published(registry, Long.MAX_VALUE);
            CountDownLatch entered = new CountDownLatch(2);
            CountDownLatch release = new CountDownLatch(1);
            doAnswer(call -> {
                Duration budget = call.getArgument(2);
                assertTrue(budget.isPositive() && budget.compareTo(Duration.ofSeconds(1)) <= 0);
                entered.countDown();
                assertTrue(release.await(3, TimeUnit.SECONDS));
                return null;
            }).when(terminals).close(any(), any(), any());
            SshTerminalStreamLifecycle lifecycle = context.getBean(SshTerminalStreamLifecycle.class);
            try (ExecutorService stopping = Executors.newVirtualThreadPerTaskExecutor()) {
                Future<?> stopped = stopping.submit(() -> {
                    lifecycle.stop();
                });
                try {
                    assertTrue(entered.await(1, TimeUnit.SECONDS));
                    assertFalse(stopped.isDone());
                    assertSame(SshTerminalStreamRegistry.Rejection.STOPPING,
                        registry.reserve(UUID.randomUUID(), SshSessionId.newId()));
                } finally {
                    release.countDown();
                }
                stopped.get(3, TimeUnit.SECONDS);
            }
            assertTrue(lifecycle.isShutdownComplete());
            assertEquals(0, registry.size());
        });
    }

    @Test
    void timedOutShutdownDoesNotCancelWorkersOrFreeTheirResources() {
        runner.run(context -> {
            SshTerminalStreamRegistry registry = context.getBean(SshTerminalStreamRegistry.class);
            published(registry, Long.MAX_VALUE);
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            AtomicInteger interrupted = new AtomicInteger();
            doAnswer(call -> {
                entered.countDown();
                try {
                    release.await(3, TimeUnit.SECONDS);
                } catch (InterruptedException failure) {
                    interrupted.incrementAndGet();
                    throw failure;
                }
                return null;
            }).when(terminals).close(any(), any(), any());
            SshTerminalStreamLifecycle lifecycle = context.getBean(SshTerminalStreamLifecycle.class);
            SshTerminalCleanupCoordinator cleanup = context.getBean(SshTerminalCleanupCoordinator.class);
            try {
                lifecycle.stop();
                assertTrue(entered.await(1, TimeUnit.SECONDS));
                assertFalse(lifecycle.isShutdownComplete());
                assertEquals(1, registry.size());
                assertEquals(1, cleanup.size());
                assertEquals(0, interrupted.get());
                verify(diagnostics).shutdownIncomplete(1, 1);
            } finally {
                release.countDown();
            }
            await().atMost(3, TimeUnit.SECONDS).until(() -> {
                cleanup.collect();
                return cleanup.size() == 0;
            });
            assertEquals(0, registry.size());
            assertEquals(0, interrupted.get());
        });
    }

    @Test
    void interruptedStopKeepsTheFlagAndSealsTheRegistryWithoutClaimingSuccess() {
        runner.run(context -> {
            SshTerminalStreamRegistry registry = context.getBean(SshTerminalStreamRegistry.class);
            published(registry, Long.MAX_VALUE);
            Thread.currentThread().interrupt();
            try {
                context.getBean(SshTerminalStreamLifecycle.class).stop();
                assertTrue(Thread.currentThread().isInterrupted());
                assertFalse(context.getBean(SshTerminalStreamLifecycle.class).isShutdownComplete());
                assertSame(SshTerminalStreamRegistry.Rejection.STOPPING,
                    registry.reserve(UUID.randomUUID(), SshSessionId.newId()));
                assertEquals(1, registry.size());
                verifyNoInteractions(terminals);
            } finally {
                Thread.interrupted();
            }
        });
    }

    @Test
    void contextShutdownRunsStreamOwnerBeforeStoppingTheCleanupExecutor() {
        AtomicReference<SshTerminalStreamLifecycle> owner = new AtomicReference<>();
        AtomicReference<ThreadPoolTaskExecutor> executor = new AtomicReference<>();
        runner.run(context -> {
            SshTerminalStreamRegistry registry = context.getBean(SshTerminalStreamRegistry.class);
            published(registry, Long.MAX_VALUE);
            owner.set(context.getBean(SshTerminalStreamLifecycle.class));
            executor.set(context.getBean(ThreadPoolTaskExecutor.class));
            owner.get().start();
        });
        assertTrue(owner.get().isShutdownComplete());
        assertTrue(executor.get().getThreadPoolExecutor().isShutdown());
    }

    @Test
    void pendingOpenIsCompensatedWhenItReturnsAfterShutdownHasStarted() {
        runner.withPropertyValues("linkssh.ssh.terminal.stream.shutdown-timeout=2s").run(context -> {
            SshTerminalStreamRegistry registry = context.getBean(SshTerminalStreamRegistry.class);
            SshTerminalStreamService service = context.getBean(SshTerminalStreamService.class);
            SshTerminalStreamLifecycle lifecycle = context.getBean(SshTerminalStreamLifecycle.class);
            UUID caller = UUID.randomUUID();
            SshSessionId parent = SshSessionId.newId();
            Opened opened = new Opened(SshTerminalId.newId(), parent, new SshTerminalSize(80, 24));
            CallerSessionValidity sessions = ignored -> true;
            CountDownLatch opening = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            when(terminals.open(any())).thenAnswer(call -> {
                opening.countDown();
                assertTrue(release.await(3, TimeUnit.SECONDS));
                return opened;
            });
            try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor()) {
                Future<SshTerminalManagement.OpenResult> result = workers.submit(() -> service.open(
                    new OpenCommand(caller, parent, opened.size(), Duration.ofSeconds(3)),
                    new SshTerminalStreamService.OpenPolicy(sessions, Duration.ofSeconds(1), Duration.ofSeconds(1))));
                assertTrue(opening.await(1, TimeUnit.SECONDS));
                Future<?> stopping = workers.submit(() -> {
                    lifecycle.stop();
                });
                try {
                    await().atMost(1, TimeUnit.SECONDS).until(() -> {
                        SshTerminalStreamRegistry.ReservationResult admission = registry.reserve(
                            UUID.randomUUID(), SshSessionId.newId());
                        if (admission instanceof Reservation extra) registry.release(extra);
                        return admission == SshTerminalStreamRegistry.Rejection.STOPPING;
                    });
                } finally {
                    release.countDown();
                }
                assertSame(SshTerminalManagement.OpenRejection.SESSION_NOT_AVAILABLE, result.get(3, TimeUnit.SECONDS));
                stopping.get(3, TimeUnit.SECONDS);
            }
            assertTrue(lifecycle.isShutdownComplete());
            assertEquals(0, registry.size());
            verify(terminals).close(eq(caller), eq(opened.terminalId()), any(Duration.class));
        });
    }

    @Test
    void repeatedStopDoesNotRepeatAnAlreadyFailedCleanup() {
        runner.run(context -> {
            published(context.getBean(SshTerminalStreamRegistry.class), Long.MAX_VALUE);
            doThrow(new IllegalStateException("Synthetic close failure")).when(terminals).close(any(), any(), any());
            SshTerminalStreamLifecycle lifecycle = context.getBean(SshTerminalStreamLifecycle.class);
            AtomicInteger callbacks = new AtomicInteger();
            lifecycle.stop(callbacks::incrementAndGet);
            lifecycle.stop(callbacks::incrementAndGet);
            assertEquals(2, callbacks.get());
            verify(terminals).close(any(), any(), any());
            assertFalse(lifecycle.isShutdownComplete());
        });
    }

    @Test
    void expiredHandshakeIsClosedThroughTheActualLifecycleAndCleanupService() {
        runner.withPropertyValues("linkssh.ssh.terminal.stream.attach-timeout=1s").run(context -> {
            SshTerminalStreamRegistry registry = context.getBean(SshTerminalStreamRegistry.class);
            SshTerminalStreamService service = context.getBean(SshTerminalStreamService.class);
            SshTerminalStreamProperties properties = context.getBean(SshTerminalStreamProperties.class);
            SshTerminalCleanupCoordinator cleanup = context.getBean(SshTerminalCleanupCoordinator.class);
            UUID caller = UUID.randomUUID();
            SshSessionId parent = SshSessionId.newId();
            Opened opened = new Opened(SshTerminalId.newId(), parent, new SshTerminalSize(80, 24));
            when(terminals.open(any())).thenReturn(opened);
            assertSame(opened, service.open(new OpenCommand(caller, parent, opened.size(), Duration.ofSeconds(2)),
                new SshTerminalStreamService.OpenPolicy(ignored -> true, properties.attachTimeout(), Duration.ofSeconds(1))));
            Attachment candidate = registry.beginAttach(caller, opened.terminalId()).orElseThrow();
            doAnswer(call -> {
                assertTrue(Thread.currentThread().isVirtual());
                assertFalse(Thread.holdsLock(registry));
                return null;
            }).when(terminals).close(eq(caller), eq(opened.terminalId()), any(Duration.class));
            context.getBean(SshTerminalStreamLifecycle.class).start();
            await().atMost(5, TimeUnit.SECONDS).until(() -> registry.size() == 0 && cleanup.size() == 0);
            assertFalse(registry.completeAttach(candidate, socket));
            assertFalse(registry.abortAttach(candidate));
            verify(terminals).open(any());
            verify(terminals).close(eq(caller), eq(opened.terminalId()), any(Duration.class));
            verifyNoMoreInteractions(terminals);
        });
    }

    @Test
    void shutdownCanDrainAnActiveBindingUsingTheExistingCleanupExecutor() {
        runner.withPropertyValues("linkssh.ssh.terminal.stream.shutdown-timeout=2s").run(context -> {
            SshTerminalStreamRegistry registry = context.getBean(SshTerminalStreamRegistry.class);
            Attachment candidate = bindingCandidate(registry, true);
            doAnswer(call -> {
                assertTrue(Thread.currentThread().isVirtual());
                assertFalse(Thread.holdsLock(registry));
                return null;
            }).when(terminals).close(any(), any(), any());
            SshTerminalStreamLifecycle lifecycle = context.getBean(SshTerminalStreamLifecycle.class);
            lifecycle.start();
            lifecycle.stop();
            assertTrue(lifecycle.isShutdownComplete());
            assertEquals(0, registry.size());
            assertEquals(0, context.getBean(SshTerminalCleanupCoordinator.class).size());
            assertFalse(registry.completeAttach(candidate, socket));
            assertFalse(registry.abortAttach(candidate));
            verify(terminals).close(eq(candidate.reservation().callerSessionId()),
                eq(candidate.terminalId()), any(Duration.class));
            verifyNoMoreInteractions(terminals);
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void explicitCloseKeepsTheSlotUntilCleanupReturnsAndRejectsBindingCallbacks(boolean active) {
        runner.run(context -> {
            SshTerminalStreamRegistry registry = context.getBean(SshTerminalStreamRegistry.class);
            SshTerminalStreamService service = context.getBean(SshTerminalStreamService.class);
            Attachment candidate = bindingCandidate(registry, active);
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            doAnswer(call -> {
                assertFalse(Thread.holdsLock(registry));
                entered.countDown();
                assertTrue(release.await(3, TimeUnit.SECONDS));
                return null;
            }).when(terminals).close(any(), any(), any());
            try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor()) {
                Future<?> closing = workers.submit(() -> {
                    service.close(candidate.reservation().callerSessionId(), candidate.terminalId(), Duration.ofSeconds(2));
                    return null;
                });
                try {
                    assertTrue(entered.await(3, TimeUnit.SECONDS));
                    assertEquals(1, registry.size());
                    assertFalse(closing.isDone());
                    assertFalse(registry.completeAttach(candidate, socket));
                    assertFalse(registry.abortAttach(candidate));
                    assertTrue(registry.beginAttach(candidate.reservation().callerSessionId(), candidate.terminalId()).isEmpty());
                } finally {
                    release.countDown();
                }
                closing.get(3, TimeUnit.SECONDS);
            }
            assertEquals(0, registry.size());
            assertFalse(registry.completeAttach(candidate, socket));
            assertFalse(registry.abortAttach(candidate));
            verify(terminals).close(eq(candidate.reservation().callerSessionId()),
                eq(candidate.terminalId()), any(Duration.class));
            verifyNoMoreInteractions(terminals);
        });
    }

    /**
     * 为实际清理装配创建一个尚未接入网络传输的候选或活动绑定。
     *
     * @param registry 当前测试容器中的共享登记
     * @param active   是否先确认进入活动状态
     * @return 原始绑定对象，用于验证迟到回调隔离
     */
    private Attachment bindingCandidate(SshTerminalStreamRegistry registry, boolean active) throws Exception {
        Reservation reservation = assertInstanceOf(Reservation.class,
            registry.reserve(UUID.randomUUID(), SshSessionId.newId()));
        Opened opened = new Opened(SshTerminalId.newId(), reservation.sessionId(), new SshTerminalSize(80, 24));
        assertSame(SshTerminalStreamRegistry.Publication.PUBLISHED,
            registry.publishOpened(reservation, opened, Long.MAX_VALUE));
        Attachment candidate = registry.beginAttach(reservation.callerSessionId(), opened.terminalId()).orElseThrow();
        if (active) {
            assertTrue(registry.completeAttach(candidate, socket));
        }
        doAnswer(call -> {
            assertFalse(Thread.holdsLock(registry));
            registry.connectionClosed(candidate, socket).ifPresent(SshTerminalStream.Connection::markClosed);
            return null;
        }).when(socket).close(any(org.springframework.web.socket.CloseStatus.class));
        return candidate;
    }

    private static Reservation published(SshTerminalStreamRegistry registry, long timeout) {
        Reservation reservation = assertInstanceOf(Reservation.class,
            registry.reserve(UUID.randomUUID(), SshSessionId.newId()));
        registry.publishOpened(reservation, new Opened(SshTerminalId.newId(),
            reservation.sessionId(), new SshTerminalSize(80, 24)), timeout);
        return reservation;
    }
}
