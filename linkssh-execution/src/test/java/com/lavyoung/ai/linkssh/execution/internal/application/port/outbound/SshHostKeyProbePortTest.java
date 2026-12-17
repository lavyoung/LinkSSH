package com.lavyoung.ai.linkssh.execution.internal.application.port.outbound;

import com.lavyoung.ai.linkssh.host.SshEndpoint;
import com.lavyoung.ai.linkssh.host.SshHostKeyFingerprint;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** 验证未信任公钥观察结果完整性和探测异常的诊断保留。 */
class SshHostKeyProbePortTest {
    private final SshEndpoint endpoint = new SshEndpoint("host.invalid", 22, "operator");
    private final SshHostKeyFingerprint fingerprint = new SshHostKeyFingerprint("SHA256:" + "A".repeat(43));

    @Test
    void shouldPreserveTargetSnapshotAndNormalizeOnlyAlgorithm() {
        var observed = new SshHostKeyProbePort.Observation(endpoint, " ssh-ed25519 ", fingerprint);
        assertSame(endpoint, observed.endpoint());
        assertSame(fingerprint, observed.fingerprint());
        assertEquals("ssh-ed25519", observed.keyAlgorithm());
    }

    @Test
    void shouldRejectMissingOrBlankObservationFields() {
        assertThrows(NullPointerException.class, () -> new SshHostKeyProbePort.Observation(null, "ssh-ed25519", fingerprint));
        assertThrows(NullPointerException.class, () -> new SshHostKeyProbePort.Observation(endpoint, null, fingerprint));
        assertThrows(NullPointerException.class, () -> new SshHostKeyProbePort.Observation(endpoint, "ssh-ed25519", null));
        assertThrows(IllegalArgumentException.class, () -> new SshHostKeyProbePort.Observation(endpoint, " ", fingerprint));
    }

    @Test
    void shouldRetainCauseWithoutIncludingUntrustedDetailsInTopLevelMessage() {
        var raw = new IllegalStateException("UNTRUSTED_PROBE_DETAIL");
        var failure = new SshHostKeyProbePort.ProbeException(SshHostKeyProbePort.Failure.UNEXPECTED, raw);
        assertSame(raw, failure.getCause());
        assertEquals(SshHostKeyProbePort.Failure.UNEXPECTED, failure.failure());
        assertFalse(failure.getMessage().contains("UNTRUSTED_PROBE_DETAIL"));
        assertThrows(NullPointerException.class, () -> new SshHostKeyProbePort.ProbeException(null, raw));
    }
}
