package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshSessionId;
import com.lavyoung.ai.linkssh.execution.SshTerminalId;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement.Opened;
import com.lavyoung.ai.linkssh.execution.SshTerminalSize;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalCleanupDispatcher.Accepted;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalCleanupDispatcher.Completion;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalCleanupDispatcher.Skipped;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalCleanupTasks.Rejection;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStream.CloseReason;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamRegistry.Reservation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.io.IOException;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * 验证实际清理执行器下的登记协调、只读结果、失败保留及流资源隔离。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
class SshTerminalCleanupDispatcherTest {

    private static final long WAIT_NANOS = TimeUnit.SECONDS.toNanos(5);
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withUserConfiguration(SshTerminalTaskConfiguration.class, SshTerminalCleanupDiagnostics.class)
        .withPropertyValues("spring.profiles.active=desktop-local", "linkssh.ssh.terminal.max-terminals=1");

    @Test
    void invalidDependenciesAndArgumentsDoNotSubmitOrReserve() {
        SshTerminalCleanupTasks tasks = new SshTerminalCleanupTasks(1);
        AsyncTaskExecutor executor = mock(AsyncTaskExecutor.class);
        assertThrows(NullPointerException.class, () -> new SshTerminalCleanupDispatcher(null, executor));
        assertThrows(NullPointerException.class, () -> new SshTerminalCleanupDispatcher(tasks, null));
        SshTerminalCleanupDispatcher dispatcher = new SshTerminalCleanupDispatcher(tasks, executor);
        assertThrows(NullPointerException.class, () -> dispatcher.submit(null, () -> null));
        assertThrows(NullPointerException.class, () -> dispatcher.submit(reservation(), null));
        assertThrows(NullPointerException.class, () -> new Accepted(null));
        assertThrows(NullPointerException.class, () -> new Skipped(null));
        assertEquals(0, tasks.size());
        verifyNoInteractions(executor);
    }

    @Test
    void acceptedCleanupRunsOnAVirtualWorkerOutsideTheRegistrationLock() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            SshTerminalCleanupTasks tasks = new SshTerminalCleanupTasks(1);
            ThreadPoolTaskExecutor executor = context.getBean("sshTerminalCleanupExecutor", ThreadPoolTaskExecutor.class);
            SshTerminalCleanupDispatcher dispatcher = new SshTerminalCleanupDispatcher(tasks, executor);
            Thread submitting = Thread.currentThread();
            AtomicInteger calls = new AtomicInteger();
            Accepted accepted = assertInstanceOf(Accepted.class, dispatcher.submit(reservation(), () -> {
                assertNotSame(submitting, Thread.currentThread());
                assertTrue(Thread.currentThread().isVirtual());
                assertFalse(Thread.holdsLock(tasks));
                assertEquals(1, tasks.size());
                calls.incrementAndGet();
                return null;
            }));
            accepted.completion().await(WAIT_NANOS);
            accepted.completion().await(0);
            assertTrue(accepted.completion().isDone());
            assertEquals(1, calls.get());
            assertEquals(0, tasks.size());
        });
    }

    @Test
    void duplicateAndCapacityRejectionsDoNotSubmitAdditionalWork() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            SshTerminalCleanupTasks tasks = new SshTerminalCleanupTasks(1);
            AsyncTaskExecutor executor = context.getBean("sshTerminalCleanupExecutor", AsyncTaskExecutor.class);
            SshTerminalCleanupDispatcher dispatcher = new SshTerminalCleanupDispatcher(tasks, executor);
            Reservation entry = reservation();
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            Accepted accepted = assertInstanceOf(Accepted.class, dispatcher.submit(entry, () -> {
                entered.countDown();
                assertTrue(release.await(5, TimeUnit.SECONDS));
                return null;
            }));
            try {
                assertTrue(entered.await(3, TimeUnit.SECONDS));
                Callable<Void> forbidden = () -> {
                    throw new AssertionError("Skipped cleanup must not execute");
                };
                assertSame(Rejection.ALREADY_REGISTERED,
                    assertInstanceOf(Skipped.class, dispatcher.submit(entry, forbidden)).reason());
                assertSame(Rejection.CAPACITY_EXCEEDED,
                    assertInstanceOf(Skipped.class, dispatcher.submit(reservation(), forbidden)).reason());
                assertEquals(1, tasks.size());
            } finally {
                release.countDown();
            }
            accepted.completion().await(WAIT_NANOS);
            assertEquals(0, tasks.size());
        });
    }

    @Test
    void checkedFailureAndSuppressedDetailsRemainAvailableToRepeatedObservers() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            SshTerminalCleanupTasks tasks = new SshTerminalCleanupTasks(1);
            AsyncTaskExecutor executor = context.getBean("sshTerminalCleanupExecutor", AsyncTaskExecutor.class);
            SshTerminalCleanupDispatcher dispatcher = new SshTerminalCleanupDispatcher(tasks, executor);
            IOException raw = new IOException("Synthetic private diagnostic marker");
            IOException related = new IOException("Synthetic suppressed diagnostic marker");
            raw.addSuppressed(related);
            Accepted accepted = assertInstanceOf(Accepted.class,
                dispatcher.submit(reservation(), () -> {
                    throw raw;
                }));
            for (int index = 0; index < 2; index++) {
                assertSame(raw, assertThrows(ExecutionException.class,
                    () -> accepted.completion().await(WAIT_NANOS)).getCause());
            }
            assertSame(related, raw.getSuppressed()[0]);
            assertTrue(accepted.completion().isDone());
            assertEquals(0, tasks.size());
            assertFalse(accepted.toString().contains("Synthetic"));
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void uncheckedAndFatalFailuresArePreservedAndReleaseOnlyTaskRegistration(boolean fatal) {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            SshTerminalCleanupTasks tasks = new SshTerminalCleanupTasks(1);
            AsyncTaskExecutor executor = context.getBean("sshTerminalCleanupExecutor", AsyncTaskExecutor.class);
            SshTerminalCleanupDispatcher dispatcher = new SshTerminalCleanupDispatcher(tasks, executor);
            AssertionError fatalFailure = new AssertionError("Synthetic fatal failure");
            IllegalStateException runtimeFailure = new IllegalStateException("Synthetic runtime failure");
            Throwable raw = fatal ? fatalFailure : runtimeFailure;
            Callable<Void> cleanup = fatal ? () -> {
                throw fatalFailure;
            }
                : () -> {
                throw runtimeFailure;
            };
            Accepted accepted = assertInstanceOf(Accepted.class, dispatcher.submit(reservation(), cleanup));
            assertSame(raw, assertThrows(ExecutionException.class,
                () -> accepted.completion().await(WAIT_NANOS)).getCause());
            assertEquals(0, tasks.size());
        });
    }

    @Test
    void executorRejectionPreservesTheOriginalExceptionAndUndoesPendingRegistration() {
        SshTerminalCleanupTasks tasks = new SshTerminalCleanupTasks(1);
        AsyncTaskExecutor executor = mock(AsyncTaskExecutor.class);
        RejectedExecutionException raw = new RejectedExecutionException("Synthetic executor rejection");
        when(executor.submit(org.mockito.ArgumentMatchers.<Callable<Void>>any())).thenThrow(raw);
        SshTerminalCleanupDispatcher dispatcher = new SshTerminalCleanupDispatcher(tasks, executor);
        AtomicBoolean ran = new AtomicBoolean();
        assertSame(raw, assertThrows(RejectedExecutionException.class,
            () -> dispatcher.submit(reservation(), () -> {
                ran.set(true);
                return null;
            })));
        assertFalse(ran.get());
        assertEquals(0, tasks.size());
    }

    @Test
    void realSaturationRejectsImmediatelyAndAllowsLaterSubmissionAfterRecovery() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            SshTerminalCleanupTasks tasks = new SshTerminalCleanupTasks(1);
            ThreadPoolTaskExecutor executor = context.getBean("sshTerminalCleanupExecutor", ThreadPoolTaskExecutor.class);
            SshTerminalCleanupDispatcher dispatcher = new SshTerminalCleanupDispatcher(tasks, executor);
            Reservation entry = reservation();
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            Future<Void> occupying = executor.submit(() -> {
                entered.countDown();
                assertTrue(release.await(5, TimeUnit.SECONDS));
                return null;
            });
            try {
                assertTrue(entered.await(3, TimeUnit.SECONDS));
                assertThrows(RejectedExecutionException.class,
                    () -> dispatcher.submit(entry, () -> {
                        throw new AssertionError("Rejected work must not run");
                    }));
                assertEquals(0, tasks.size());
            } finally {
                release.countDown();
            }
            occupying.get(3, TimeUnit.SECONDS);
            await().atMost(3, TimeUnit.SECONDS).until(() -> executor.getActiveCount() == 0);
            Accepted retry = assertInstanceOf(Accepted.class, dispatcher.submit(entry, () -> null));
            retry.completion().await(WAIT_NANOS);
            assertEquals(0, tasks.size());
        });
    }

    @Test
    void observerTimeoutDoesNotCancelOrReleaseTheRunningCleanup() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            SshTerminalCleanupTasks tasks = new SshTerminalCleanupTasks(1);
            AsyncTaskExecutor executor = context.getBean("sshTerminalCleanupExecutor", AsyncTaskExecutor.class);
            SshTerminalCleanupDispatcher dispatcher = new SshTerminalCleanupDispatcher(tasks, executor);
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            Accepted accepted = assertInstanceOf(Accepted.class, dispatcher.submit(reservation(), () -> {
                entered.countDown();
                assertTrue(release.await(5, TimeUnit.SECONDS));
                return null;
            }));
            try {
                assertTrue(entered.await(3, TimeUnit.SECONDS));
                assertThrows(TimeoutException.class, () -> accepted.completion().await(0));
                assertFalse(accepted.completion().isDone());
                assertEquals(1, tasks.size());
            } finally {
                release.countDown();
            }
            accepted.completion().await(WAIT_NANOS);
            assertEquals(0, tasks.size());
        });
    }

    @Test
    void interruptedObserverLeavesCleanupRunningAndCanObserveItLater() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            SshTerminalCleanupTasks tasks = new SshTerminalCleanupTasks(1);
            AsyncTaskExecutor executor = context.getBean("sshTerminalCleanupExecutor", AsyncTaskExecutor.class);
            SshTerminalCleanupDispatcher dispatcher = new SshTerminalCleanupDispatcher(tasks, executor);
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            Accepted accepted = assertInstanceOf(Accepted.class, dispatcher.submit(reservation(), () -> {
                entered.countDown();
                assertTrue(release.await(5, TimeUnit.SECONDS));
                return null;
            }));
            try {
                assertTrue(entered.await(3, TimeUnit.SECONDS));
                Thread.currentThread().interrupt();
                assertThrows(InterruptedException.class, () -> accepted.completion().await(WAIT_NANOS));
                Thread.currentThread().interrupt();
                assertTrue(Thread.currentThread().isInterrupted());
                assertFalse(accepted.completion().isDone());
                assertEquals(1, tasks.size());
            } finally {
                Thread.interrupted();
                release.countDown();
            }
            accepted.completion().await(WAIT_NANOS);
            assertEquals(0, tasks.size());
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void streamServiceStillOwnsTheDecisionToReleaseResourceRegistration(boolean fail) {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            SshTerminalCleanupTasks tasks = new SshTerminalCleanupTasks(1);
            AsyncTaskExecutor executor = context.getBean("sshTerminalCleanupExecutor", AsyncTaskExecutor.class);
            SshTerminalCleanupDispatcher dispatcher = new SshTerminalCleanupDispatcher(tasks, executor);
            SshTerminalStreamRegistry streams = new SshTerminalStreamRegistry(1);
            Reservation entry = assertInstanceOf(Reservation.class,
                streams.reserve(UUID.randomUUID(), SshSessionId.newId()));
            Opened opened = new Opened(SshTerminalId.newId(), entry.sessionId(), new SshTerminalSize(80, 24));
            streams.publishOpened(entry, opened, 1);
            await().atMost(3, TimeUnit.SECONDS).until(() -> streams.findAttachTimeoutCandidates().contains(entry));
            SshTerminalManagement terminals = mock(SshTerminalManagement.class);
            IllegalStateException raw = new IllegalStateException("Synthetic terminal failure");
            if (fail) {
                doThrow(raw).when(terminals).close(eq(entry.callerSessionId()), eq(opened.terminalId()), any(Duration.class));
            }
            SshTerminalStreamService service = new SshTerminalStreamService(streams, terminals);
            Accepted accepted = assertInstanceOf(Accepted.class, dispatcher.submit(entry, () -> {
                service.close(entry, CloseReason.ATTACH_TIMEOUT, Duration.ofSeconds(5));
                return null;
            }));
            if (fail) {
                assertSame(raw, assertThrows(ExecutionException.class,
                    () -> accepted.completion().await(WAIT_NANOS)).getCause());
                assertSame(entry, streams.findOwned(entry.callerSessionId(), opened.terminalId()).orElseThrow());
                assertEquals(1, streams.size());
            } else {
                accepted.completion().await(WAIT_NANOS);
                assertEquals(0, streams.size());
            }
            assertEquals(0, tasks.size());
            verify(terminals).close(eq(entry.callerSessionId()), eq(opened.terminalId()), any(Duration.class));
        });
    }

    @Test
    void resultHandleExposesNoCancellationOrMutableFuture() {
        assertThat(Completion.class.getDeclaredMethods())
            .noneMatch(method -> method.getName().equals("cancel")
                || Future.class.isAssignableFrom(method.getReturnType()));
    }

    private static Reservation reservation() {
        return new Reservation(UUID.randomUUID(), UUID.randomUUID(), SshSessionId.newId());
    }
}
