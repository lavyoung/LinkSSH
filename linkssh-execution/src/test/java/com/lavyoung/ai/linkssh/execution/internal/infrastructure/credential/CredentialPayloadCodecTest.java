package com.lavyoung.ai.linkssh.execution.internal.infrastructure.credential;

import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.CredentialStoreUnavailableException;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.PasswordCredentialMaterial;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.PrivateKeyCredentialMaterial;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshCredentialMaterial;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.ByteBuffer;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证凭据正文的字段边界、格式拒绝和材料所有权。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
class CredentialPayloadCodecTest {

    private final CredentialPayloadCodec codec = new CredentialPayloadCodec();

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 16_384})
    void shouldRoundTripPasswordIncludingBoundaryLengths(int length) {
        char[] password = new char[length];
        // 合成字符覆盖 NUL、中文及代理项，检查 Java char 的逐项保真。
        for (int index = 0; index < length; index++) {
            password[index] = (char) (index * 257);
        }
        byte[] payload = null;
        try (var original = new PasswordCredentialMaterial(password)) {
            payload = codec.encode(original);
            assertEquals(CredentialPayloadCodec.PASSWORD_TYPE, codec.typeOf(original));
            try (var restored = codec.decode(CredentialPayloadCodec.PASSWORD_TYPE, payload)) {
                assertInstanceOf(PasswordCredentialMaterial.class, restored);
                char[] actual = ((PasswordCredentialMaterial) restored).copyPassword();
                try {
                    assertTrue(Arrays.equals(password, actual));
                } finally {
                    Arrays.fill(actual, '\0');
                }
            }
            // 编码器不负责关闭调用方的原始材料。
            char[] remaining = original.copyPassword();
            try {
                assertTrue(Arrays.equals(password, remaining));
            } finally {
                Arrays.fill(remaining, '\0');
            }
        } finally {
            Arrays.fill(password, '\0');
            if (payload != null) {
                Arrays.fill(payload, (byte) 0);
            }
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 16_384})
    void shouldRoundTripMaximumPrivateKeyWithOptionalPassphrase(int passphraseLength) {
        byte[] privateKey = new byte[1024 * 1024];
        char[] passphrase = new char[passphraseLength];
        byte[] payload = null;
        try (var original = new PrivateKeyCredentialMaterial(privateKey, passphrase)) {
            payload = codec.encode(original);
            assertEquals(CredentialPayloadCodec.PRIVATE_KEY_TYPE, codec.typeOf(original));
            try (var restored = codec.decode(CredentialPayloadCodec.PRIVATE_KEY_TYPE, payload)) {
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
            if (payload != null) {
                Arrays.fill(payload, (byte) 0);
            }
        }
    }

    @Test
    void shouldRejectFieldsAboveLimits() {
        char[] oversizedCharacters = new char[16_385];
        byte[] oversizedKey = new byte[1024 * 1024 + 1];
        byte[] smallKey = new byte[1];
        try (var password = new PasswordCredentialMaterial(oversizedCharacters);
             var key = new PrivateKeyCredentialMaterial(oversizedKey);
             var passphrase = new PrivateKeyCredentialMaterial(smallKey, oversizedCharacters)) {
            assertThrows(IllegalArgumentException.class, () -> codec.encode(password));
            assertThrows(IllegalArgumentException.class, () -> codec.encode(key));
            assertThrows(IllegalArgumentException.class, () -> codec.encode(passphrase));
        } finally {
            Arrays.fill(oversizedCharacters, '\0');
            Arrays.fill(oversizedKey, (byte) 0);
            Arrays.fill(smallKey, (byte) 0);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, Integer.MAX_VALUE, 16_385, 1})
    void shouldRejectInvalidOrTruncatedPasswordLengths(int length) {
        byte[] payload = ByteBuffer.allocate(4).putInt(length).array();
        assertThrows(CredentialStoreUnavailableException.class,
            () -> codec.decode(CredentialPayloadCodec.PASSWORD_TYPE, payload));
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 0, Integer.MAX_VALUE, 1024 * 1024 + 1, 1})
    void shouldRejectInvalidOrTruncatedPrivateKeyLengths(int length) {
        byte[] payload = ByteBuffer.allocate(4).putInt(length).array();
        assertThrows(CredentialStoreUnavailableException.class,
            () -> codec.decode(CredentialPayloadCodec.PRIVATE_KEY_TYPE, payload));
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2})
    void shouldRejectTruncationAndTrailingData(int type) {
        byte[] valid = type == 1
            ? ByteBuffer.allocate(4).putInt(0).array()
            : ByteBuffer.allocate(9).putInt(1).put((byte) 0).putInt(0).array();
        for (int length = 0; length < valid.length; length++) {
            byte[] truncated = Arrays.copyOf(valid, length);
            assertThrows(CredentialStoreUnavailableException.class,
                () -> codec.decode((byte) type, truncated));
        }
        byte[] appended = Arrays.copyOf(valid, valid.length + 1);
        assertThrows(CredentialStoreUnavailableException.class,
            () -> codec.decode((byte) type, appended));
    }

    @Test
    void shouldRejectUnknownTypeOversizedPayloadAndClosedMaterial() {
        assertThrows(CredentialStoreUnavailableException.class,
            () -> codec.decode((byte) 3, new byte[4]));
        assertThrows(CredentialStoreUnavailableException.class,
            () -> codec.decode((byte) 1, new byte[CredentialPayloadCodec.MAX_PAYLOAD_BYTES + 1]));
        SshCredentialMaterial closed = new PasswordCredentialMaterial(new char[0]);
        closed.close();
        assertThrows(IllegalStateException.class, () -> codec.encode(closed));
    }
}
