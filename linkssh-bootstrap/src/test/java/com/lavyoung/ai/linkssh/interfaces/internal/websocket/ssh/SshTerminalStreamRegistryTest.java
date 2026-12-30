package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshTerminalId;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamRegistry.Reservation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证终端实际行为与资源边界。
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
@Timeout(15)
class SshTerminalStreamRegistryTest {

    @Test
    void capacityAndOriginalReservationAreEnforced() throws Exception {
        try (SshTerminalStreamTestSupport f = new SshTerminalStreamTestSupport()) {
            assertThrows(IllegalArgumentException.class, () -> new SshTerminalStreamRegistry(0));
            SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(1);
            Reservation original = new Reservation(UUID.randomUUID(), f.caller, f.parent);
            SshTerminalStream first = new SshTerminalStream(f.service, original);
            assertTrue(registry.add(first));
            assertFalse(registry.add(first));
            assertFalse(registry.add(new SshTerminalStream(f.service,
                new Reservation(UUID.randomUUID(), f.caller, f.parent))));
            assertSame(first, registry.find(original).orElseThrow());
            assertTrue(registry.find(new Reservation(original.operationId(), f.caller, f.parent)).isEmpty());
            registry.remove(new SshTerminalStream(f.service, original));
            assertEquals(1, registry.size());
            registry.remove(first);
            registry.remove(first);
            assertEquals(0, registry.size());
        }
    }

    @Test
    void onlyOwnedPublishedTerminalsAreVisible() throws Exception {
        try (SshTerminalStreamTestSupport f = new SshTerminalStreamTestSupport()) {
            f.open();
            assertSame(f.stream(), f.registry.find(f.caller, f.terminal).orElseThrow());
            assertTrue(f.registry.find(UUID.randomUUID(), f.terminal).isEmpty());
            assertTrue(f.registry.find(f.caller, SshTerminalId.newId()).isEmpty());
            assertThrows(NullPointerException.class, () -> f.registry.find(null, f.terminal));
        }
    }

    @Test
    void snapshotsAreImmutableAndStoppingKeepsExistingResources() throws Exception {
        try (SshTerminalStreamTestSupport f = new SshTerminalStreamTestSupport()) {
            f.open();
            List<SshTerminalStream> snapshot = f.registry.snapshot();
            assertThrows(UnsupportedOperationException.class, snapshot::clear);
            f.registry.stopAdmission();
            assertFalse(f.registry.add(new SshTerminalStream(f.service,
                new Reservation(UUID.randomUUID(), f.caller, f.parent))));
            assertEquals(1, f.registry.size());
            assertNotNull(f.stream());
            assertNull(f.service.close(f.caller, f.terminal, Duration.ofSeconds(1)).errorId());
            assertEquals(1, snapshot.size());
            assertEquals(0, f.registry.size());
        }
    }

    @Test
    void concurrentAdmissionCannotExceedTheLimit() throws Exception {
        try (SshTerminalStreamTestSupport f = new SshTerminalStreamTestSupport();
             ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor()) {
            SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(4);
            CountDownLatch start = new CountDownLatch(1);
            List<Future<Boolean>> results = new ArrayList<>();
            for (int index = 0; index < 32; index++) {
                results.add(workers.submit(() -> {
                    start.await();
                    return registry.add(new SshTerminalStream(f.service,
                        new Reservation(UUID.randomUUID(), f.caller, f.parent)));
                }));
            }
            start.countDown();
            int accepted = 0;
            for (Future<Boolean> result : results) if (result.get(2, TimeUnit.SECONDS)) accepted++;
            assertEquals(4, accepted);
            assertEquals(4, registry.size());
        }
    }

    @Test
    void anOldRemovalCannotEraseAReplacementOperation() throws Exception {
        try (SshTerminalStreamTestSupport f = new SshTerminalStreamTestSupport()) {
            SshTerminalStreamRegistry registry = new SshTerminalStreamRegistry(1);
            Reservation reservation = new Reservation(UUID.randomUUID(), f.caller, f.parent);
            SshTerminalStream old = new SshTerminalStream(f.service, reservation);
            SshTerminalStream replacement = new SshTerminalStream(f.service, reservation);
            assertTrue(registry.add(old));
            registry.remove(old);
            assertTrue(registry.add(replacement));
            registry.remove(old);
            assertSame(replacement, registry.find(reservation).orElseThrow());
        }
    }
}
