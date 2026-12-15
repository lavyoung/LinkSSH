package com.lavyoung.ai.linkssh.execution.internal.infrastructure.credential;

import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.CredentialStoreUnavailableException;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.PasswordCredentialMaterial;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.PrivateKeyCredentialMaterial;
import com.lavyoung.ai.linkssh.host.CredentialReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.security.SecureRandom;
import java.util.Arrays;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证真实 JCE 加解密、文件认证边界和调用方材料的生命周期。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
class CredentialFileCodecTest {

    private final CredentialFileCodec codec = new CredentialFileCodec();
    private final CredentialReference reference = new CredentialReference(UUID.randomUUID());
    private final byte[] key = new byte[32];

    CredentialFileCodecTest() {
        new SecureRandom().nextBytes(key);
    }

    @AfterEach
    void clearKey() {
        Arrays.fill(key, (byte) 0);
    }

    @Test
    void shouldRoundTripPasswordAndKeepCallerInputsUsable() {
        char[] password = new char[] {'\0', '\u4e2d', '\ud83d', '\ude00'};
        byte[] originalKey = key.clone();
        try (var original = new PasswordCredentialMaterial(password)) {
            byte[] file = codec.encode(reference, original, key);
            try (var restored = codec.decode(reference, file, key)) {
                assertInstanceOf(PasswordCredentialMaterial.class, restored);
                char[] actual = ((PasswordCredentialMaterial) restored).copyPassword();
                try {
                    assertTrue(Arrays.equals(password, actual));
                } finally {
                    Arrays.fill(actual, '\0');
                }
            }
            char[] remaining = original.copyPassword();
            try {
                assertTrue(Arrays.equals(password, remaining));
                assertTrue(Arrays.equals(originalKey, key));
            } finally {
                Arrays.fill(remaining, '\0');
            }
        } finally {
            Arrays.fill(password, '\0');
            Arrays.fill(originalKey, (byte) 0);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 8})
    void shouldRoundTripPrivateKeyWithOptionalPassphrase(int passphraseLength) {
        byte[] privateKey = new byte[8192];
        char[] passphrase = new char[passphraseLength];
        new SecureRandom().nextBytes(privateKey);
        try (var original = new PrivateKeyCredentialMaterial(privateKey, passphrase)) {
            byte[] file = codec.encode(reference, original, key);
            try (var restored = codec.decode(reference, file, key)) {
                assertInstanceOf(PrivateKeyCredentialMaterial.class, restored);
                byte[] actualKey = ((PrivateKeyCredentialMaterial) restored).copyPrivateKey();
                char[] actualPassphrase = ((PrivateKeyCredentialMaterial) restored).copyPassphrase();
                try {
                    assertTrue(Arrays.equals(privateKey, actualKey));
                    assertTrue(Arrays.equals(passphrase, actualPassphrase));
                } finally {
                    Arrays.fill(actualKey, (byte) 0);
                    Arrays.fill(actualPassphrase, '\0');
                }
            }
        } finally {
            Arrays.fill(privateKey, (byte) 0);
            Arrays.fill(passphrase, '\0');
        }
    }

    @Test
    void shouldGenerateDifferentNoncesForRepeatedEncryptionWithSameKey() {
        try (var material = new PasswordCredentialMaterial(new char[0])) {
            byte[] first = codec.encode(reference, material, key);
            byte[] second = codec.encode(reference, material, key);
            // 首版格式中 nonce 位于三个单字节字段之后，范围为 [7, 19)。
            assertFalse(Arrays.equals(
                Arrays.copyOfRange(first, 7, 19), Arrays.copyOfRange(second, 7, 19)
            ));
            try (var firstResult = codec.decode(reference, first, key);
                 var secondResult = codec.decode(reference, second, key)) {
                assertInstanceOf(PasswordCredentialMaterial.class, firstResult);
                assertInstanceOf(PasswordCredentialMaterial.class, secondResult);
            }
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 4, 5, 6, 7, 19, 38})
    void shouldRejectTamperedHeaderNonceCiphertextAndTag(int offset) {
        byte[] file = encodeEmptyPassword();
        file[offset] ^= 1;
        assertUnavailable(reference, file, key);
    }

    @Test
    void shouldAuthenticateEvenSupportedCredentialType() {
        byte[] file = encodeEmptyPassword();
        file[5] = CredentialPayloadCodec.PRIVATE_KEY_TYPE;
        assertUnavailable(reference, file, key);
    }

    @Test
    void shouldRejectDifferentUuidEvenWithSameKey() {
        CredentialReference other = new CredentialReference(UUID.randomUUID());
        assertUnavailable(other, encodeEmptyPassword(), key);
    }

    @Test
    void shouldRejectDifferentKey() {
        byte[] wrongKey = key.clone();
        try {
            wrongKey[0] ^= 1;
            assertUnavailable(reference, encodeEmptyPassword(), wrongKey);
        } finally {
            Arrays.fill(wrongKey, (byte) 0);
        }
    }

    @Test
    void shouldRejectEveryTruncationAndTrailingBytes() {
        byte[] file = encodeEmptyPassword();
        for (int length = 0; length < file.length; length++) {
            assertUnavailable(reference, Arrays.copyOf(file, length), key);
        }
        assertUnavailable(reference, Arrays.copyOf(file, file.length + 1), key);
    }

    @Test
    void shouldRejectOversizedFileBeforeDecryption() {
        assertUnavailable(reference, new byte[CredentialFileCodec.MAX_FILE_BYTES + 1], key);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 16, 31, 33})
    void shouldRejectInvalidKeyLengths(int length) {
        byte[] invalidKey = new byte[length];
        try (var material = new PasswordCredentialMaterial(new char[0])) {
            assertThrows(IllegalArgumentException.class,
                () -> codec.encode(reference, material, invalidKey));
            byte[] file = encodeEmptyPassword();
            assertThrows(IllegalArgumentException.class,
                () -> codec.decode(reference, file, invalidKey));
        }
    }

    private byte[] encodeEmptyPassword() {
        try (var material = new PasswordCredentialMaterial(new char[0])) {
            return codec.encode(reference, material, key);
        }
    }

    private void assertUnavailable(CredentialReference target, byte[] file, byte[] encryptionKey) {
        CredentialStoreUnavailableException exception = assertThrows(
            CredentialStoreUnavailableException.class,
            () -> codec.decode(target, file, encryptionKey)
        );
        assertEquals("Credential store is unavailable", exception.getMessage());
        assertNotNull(exception.reason());
    }
}
