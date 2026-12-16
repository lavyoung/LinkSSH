package com.lavyoung.ai.linkssh.execution.internal.infrastructure.credential;

import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.CredentialStoreFailure;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.CredentialStoreUnavailableException;
import com.lavyoung.ai.linkssh.host.CredentialReference;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.WString;
import com.sun.jna.platform.win32.Win32Exception;
import com.sun.jna.platform.win32.WinError;
import com.sun.jna.ptr.PointerByReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.security.SecureRandom;
import java.util.Arrays;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 通过受控原生函数替身验证错误映射与读取内存清理，不创建真实密钥链条目。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
@EnabledOnOs(OS.WINDOWS)
class WindowsCredentialManagerKeyStoreTest {

    private final CredentialReference reference = new CredentialReference(UUID.randomUUID());

    @ParameterizedTest
    @ValueSource(ints = {5, 1312})
    void shouldPreserveNativeReadAndDeleteErrors(int errorCode) {
        var api = mock(WindowsCredentialManagerKeyStore.CredentialApi.class);
        when(api.CredReadW(any(WString.class), eq(1), eq(0), any(PointerByReference.class)))
            .thenAnswer(call -> { Native.setLastError(errorCode); return false; });
        when(api.CredDeleteW(any(WString.class), eq(1), eq(0)))
            .thenAnswer(call -> { Native.setLastError(errorCode); return false; });
        try (var bindings = mockStatic(Native.class, CALLS_REAL_METHODS)) {
            bindings.when(() -> Native.load("Advapi32", WindowsCredentialManagerKeyStore.CredentialApi.class))
                .thenReturn(api);
            var store = new WindowsCredentialManagerKeyStore("com.lavyoung.ai.linkssh.mock");
            assertNativeFailure(assertThrows(CredentialStoreUnavailableException.class,
                () -> store.find(reference)), errorCode);
            assertNativeFailure(assertThrows(CredentialStoreUnavailableException.class,
                () -> store.delete(reference)), errorCode);
        }
        verify(api, never()).CredFree(any());
    }

    @Test
    void shouldPreserveNativeWriteError() {
        var api = mock(WindowsCredentialManagerKeyStore.CredentialApi.class);
        when(api.CredReadW(any(), eq(1), eq(0), any())).thenAnswer(call -> {
            Native.setLastError(WinError.ERROR_NOT_FOUND);
            return false;
        });
        when(api.CredWriteW(any(), eq(0))).thenAnswer(call -> {
            Native.setLastError(WinError.ERROR_ACCESS_DENIED);
            return false;
        });
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        byte[] original = key.clone();
        try (var bindings = mockStatic(Native.class, CALLS_REAL_METHODS)) {
            bindings.when(() -> Native.load("Advapi32", WindowsCredentialManagerKeyStore.CredentialApi.class))
                .thenReturn(api);
            var store = new WindowsCredentialManagerKeyStore("com.lavyoung.ai.linkssh.mock");
            assertNativeFailure(assertThrows(CredentialStoreUnavailableException.class,
                () -> store.create(reference, key)), WinError.ERROR_ACCESS_DENIED);
            assertTrue(Arrays.equals(key, original));
        } finally {
            Arrays.fill(key, (byte) 0);
            Arrays.fill(original, (byte) 0);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {31, 32})
    void shouldClearNativeBlobBeforeFreeOnSuccessAndInvalidKey(int length) {
        var api = mock(WindowsCredentialManagerKeyStore.CredentialApi.class);
        byte[] key = new byte[length];
        new SecureRandom().nextBytes(key);
        try (Memory blob = new Memory(length);
             var bindings = mockStatic(Native.class, CALLS_REAL_METHODS)) {
            blob.write(0, key, 0, length);
            var credential = new WindowsCredentialManagerKeyStore.NativeCredential();
            credential.type = 1;
            credential.blobSize = length;
            credential.blob = blob;
            credential.write();
            when(api.CredReadW(any(), eq(1), eq(0), any())).thenAnswer(call -> {
                ((PointerByReference) call.getArgument(3)).setValue(credential.getPointer());
                return true;
            });
            doAnswer(call -> {
                assertTrue(Arrays.equals(new byte[length], blob.getByteArray(0, length)));
                return null;
            }).when(api).CredFree(credential.getPointer());
            bindings.when(() -> Native.load("Advapi32", WindowsCredentialManagerKeyStore.CredentialApi.class))
                .thenReturn(api);
            var store = new WindowsCredentialManagerKeyStore("com.lavyoung.ai.linkssh.mock");
            if (length == 32) {
                byte[] result = store.find(reference).orElseThrow();
                try {
                    assertTrue(Arrays.equals(key, result));
                } finally {
                    Arrays.fill(result, (byte) 0);
                }
            } else {
                assertEquals(CredentialStoreFailure.INVALID_KEY,
                    assertThrows(CredentialStoreUnavailableException.class, () -> store.find(reference)).reason());
            }
            verify(api).CredFree(credential.getPointer());
            credential.clear();
            blob.clear();
        } finally {
            Arrays.fill(key, (byte) 0);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 16, 31, 33})
    void shouldRejectInvalidArgumentsBeforeNativeCalls(int length) {
        var api = mock(WindowsCredentialManagerKeyStore.CredentialApi.class);
        try (var bindings = mockStatic(Native.class, CALLS_REAL_METHODS)) {
            bindings.when(() -> Native.load("Advapi32", WindowsCredentialManagerKeyStore.CredentialApi.class))
                .thenReturn(api);
            var store = new WindowsCredentialManagerKeyStore("com.lavyoung.ai.linkssh.mock");
            assertThrows(IllegalArgumentException.class, () -> store.create(reference, new byte[length]));
            assertThrows(NullPointerException.class, () -> store.create(reference, null));
            assertThrows(NullPointerException.class, () -> store.find(null));
            assertThrows(NullPointerException.class, () -> store.delete(null));
        }
        verifyNoInteractions(api);
    }

    private static void assertNativeFailure(CredentialStoreUnavailableException failure, int errorCode) {
        assertEquals(errorCode == WinError.ERROR_ACCESS_DENIED
            ? CredentialStoreFailure.ACCESS_DENIED : CredentialStoreFailure.STORAGE_UNAVAILABLE, failure.reason());
        assertEquals("Credential store is unavailable", failure.getMessage());
        assertInstanceOf(Win32Exception.class, failure.getCause());
        assertEquals(errorCode, ((Win32Exception) failure.getCause()).getErrorCode());
    }
}
