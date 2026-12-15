package com.lavyoung.ai.linkssh.execution.internal.application.port.outbound;

import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 验证凭据失败分类、固定顶层消息和内部 cause 保留。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
class CredentialStoreUnavailableExceptionTest {

    @Test
    void shouldPreserveCauseWithoutCopyingItsMessage() {
        IOException cause = new IOException("synthetic-internal-detail");
        var failure = new CredentialStoreUnavailableException(CredentialStoreFailure.IO_FAILURE, cause);
        assertSame(cause, failure.getCause());
        assertEquals("Credential store is unavailable", failure.getMessage());
        assertEquals(CredentialStoreFailure.IO_FAILURE, failure.reason());
        assertEquals("Credential store is unavailable", new CredentialStoreUnavailableException(cause).getMessage());
    }

    @Test
    void shouldKeepDefaultClassificationAndRejectNullReason() {
        assertEquals(CredentialStoreFailure.STORAGE_UNAVAILABLE,
            new CredentialStoreUnavailableException().reason());
        assertThrows(NullPointerException.class, () -> new CredentialStoreUnavailableException(null, null));
    }
}
