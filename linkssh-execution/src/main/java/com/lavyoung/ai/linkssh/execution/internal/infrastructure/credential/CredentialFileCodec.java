package com.lavyoung.ai.linkssh.execution.internal.infrastructure.credential;

import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.CredentialStoreUnavailableException;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.CredentialStoreFailure;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshCredentialMaterial;
import com.lavyoung.ai.linkssh.host.CredentialReference;

import javax.crypto.Cipher;
import javax.crypto.AEADBadTagException;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;

/**
 * 编解码版本化的 AES-256-GCM 凭据文件。
 *
 * <p>文件头保存格式标识、版本、凭据类型和 nonce。AAD 绑定格式标识、
 * 版本、凭据类型及凭据 UUID，正文通过认证解密后才能还原为凭据材料。</p>
 *
 * <p>调用方负责管理传入密钥和凭据材料的生命周期。本类负责清理
 * 正文编码和解密产生的临时明文数组。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
final class CredentialFileCodec {

    /**
     * 大端序编码后的 ASCII 标识 LSHC。
     */
    private static final int MAGIC = 0x4C534843;

    /**
     * 当前支持的文件格式版本。
     */
    private static final byte FORMAT_VERSION = 1;

    /**
     * AES-256 数据加密密钥的字节长度。
     */
    private static final int KEY_BYTES = 32;

    /**
     * 当前格式固定使用的 GCM nonce 字节长度。
     */
    private static final int NONCE_BYTES = 12;

    /**
     * GCM 认证标签的位长度。
     */
    private static final int TAG_BITS = 128;

    /**
     * GCM 认证标签的字节长度。
     */
    private static final int TAG_BYTES = TAG_BITS / Byte.SIZE;

    /**
     * 文件头长度，包含 magic、三个单字节字段和 nonce。
     */
    private static final int HEADER_BYTES = Integer.BYTES + Byte.BYTES * 3 + NONCE_BYTES;

    /**
     * 最小正文包含一个四字节的密码字符数量。
     */
    private static final int MIN_FILE_BYTES = HEADER_BYTES + Integer.BYTES + TAG_BYTES;

    /**
     * 文件长度上限，用于在解密前限制输入大小。
     */
    static final int MAX_FILE_BYTES = HEADER_BYTES + CredentialPayloadCodec.MAX_PAYLOAD_BYTES + TAG_BYTES;

    /**
     * AAD 包含 magic、版本、类型和 UUID 的两个 long。
     */
    private static final int AAD_BYTES = Integer.BYTES + Byte.BYTES * 2 + Long.BYTES * 2;

    /**
     * 为每次加密生成新的 nonce。
     */
    private final SecureRandom secureRandom = new SecureRandom();

    /**
     * 负责凭据正文的字段编码与边界检查。
     */
    private final CredentialPayloadCodec payloadCodec = new CredentialPayloadCodec();

    /**
     * 将凭据材料编码为完整的加密文件内容。
     *
     * <p>每次调用重新生成 nonce。调用方必须独占使用传入的密钥和凭据材料，
     * 并在操作完成后负责清零密钥及关闭凭据材料。</p>
     *
     * @param reference     凭据的稳定引用，用于构造 AAD
     * @param material      需要加密的短生命周期凭据材料
     * @param encryptionKey 当前凭据对应的 32 字节 DEK
     * @return 包含文件头、密文和认证标签的独立数组
     * @throws NullPointerException                当任一参数为 {@code null} 时抛出
     * @throws IllegalArgumentException            当密钥长度或凭据字段长度非法时抛出
     * @throws IllegalStateException               当凭据材料已经关闭时抛出
     * @throws CredentialStoreUnavailableException 当加密操作失败时抛出
     */
    byte[] encode(CredentialReference reference, SshCredentialMaterial material, byte[] encryptionKey) {
        Objects.requireNonNull(reference, "Credential reference must not be null");
        Objects.requireNonNull(material, "Credential material must not be null");
        validateKey(encryptionKey);

        byte credentialType = payloadCodec.typeOf(material);
        byte[] nonce = new byte[NONCE_BYTES];
        secureRandom.nextBytes(nonce);

        byte[] payload = payloadCodec.encode(material);
        try {
            Cipher cipher = createCipher(Cipher.ENCRYPT_MODE, reference, credentialType, encryptionKey, nonce);
            byte[] ciphertext = cipher.doFinal(payload);
            ByteBuffer buffer = ByteBuffer.allocate(HEADER_BYTES + ciphertext.length).order(ByteOrder.BIG_ENDIAN);
            buffer.putInt(MAGIC);
            buffer.put(FORMAT_VERSION);
            buffer.put(credentialType);
            buffer.put((byte) NONCE_BYTES);
            buffer.put(nonce);
            buffer.put(ciphertext);
            return buffer.array();
        } catch (GeneralSecurityException e) {
            throw new CredentialStoreUnavailableException(CredentialStoreFailure.CRYPTO_FAILURE, e);
        } finally {
            Arrays.fill(payload, (byte) 0);
        }
    }

    /**
     * 验证并解密完整的凭据文件内容。
     *
     * <p>先检查文件长度和文件头，再执行认证解密。只有认证通过的正文
     * 才能交给字段编码器解析。</p>
     *
     * <p>调用期间，调用方必须保证输入数组和密钥不会被并发修改。
     * 返回的凭据材料由调用方使用并关闭，密钥仍由调用方负责清零。</p>
     *
     * @param reference     当前需要解析的凭据引用
     * @param fileContent   完整的加密文件内容
     * @param encryptionKey 当前凭据对应的 32 字节 DEK
     * @return 新的、由调用方独占的凭据材料
     * @throws NullPointerException                当任一参数为 {@code null} 时抛出
     * @throws IllegalArgumentException            当密钥长度不是 32 字节时抛出
     * @throws CredentialStoreUnavailableException 当格式非法、文件损坏、
     *                                             UUID 或密钥不匹配、认证失败或正文非法时抛出
     */
    SshCredentialMaterial decode(CredentialReference reference, byte[] fileContent, byte[] encryptionKey) {
        Objects.requireNonNull(reference, "Credential reference must not be null");
        Objects.requireNonNull(fileContent, "Credential file content must not be null");
        validateKey(encryptionKey);

        if (fileContent.length < MIN_FILE_BYTES || fileContent.length > MAX_FILE_BYTES) {
            throw new CredentialStoreUnavailableException(CredentialStoreFailure.INVALID_FORMAT);
        }

        ByteBuffer buffer = ByteBuffer.wrap(fileContent).order(ByteOrder.BIG_ENDIAN);

        int magic = buffer.getInt();
        byte version = buffer.get();
        byte credentialType = buffer.get();
        int nonceLength = Byte.toUnsignedInt(buffer.get());

        if (magic != MAGIC || version != FORMAT_VERSION || !CredentialPayloadCodec.isSupportedType(credentialType)
            || nonceLength != NONCE_BYTES) {
            throw new CredentialStoreUnavailableException(CredentialStoreFailure.INVALID_FORMAT);
        }

        byte[] nonce = new byte[NONCE_BYTES];
        buffer.get(nonce);

        byte[] payload = null;

        try {
            Cipher cipher = createCipher(Cipher.DECRYPT_MODE, reference, credentialType, encryptionKey, nonce);
            payload = cipher.doFinal(fileContent, HEADER_BYTES, fileContent.length - HEADER_BYTES);
            return payloadCodec.decode(credentialType, payload);
        } catch (AEADBadTagException e) {
            throw new CredentialStoreUnavailableException(CredentialStoreFailure.AUTHENTICATION_FAILED, e);
        } catch (GeneralSecurityException e) {
            throw new CredentialStoreUnavailableException(CredentialStoreFailure.CRYPTO_FAILURE, e);
        } finally {
            if (payload != null) {
                Arrays.fill(payload, (byte) 0);
            }
        }
    }

    private Cipher createCipher(int mode, CredentialReference reference, byte credentialType,
                                byte[] encryptionKey, byte[] nonce) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        SecretKeySpec key = new SecretKeySpec(encryptionKey, "AES");
        GCMParameterSpec parameter = new GCMParameterSpec(TAG_BITS, nonce);

        UUID value = reference.value();
        byte[] additionalAuthenticatedData = ByteBuffer.allocate(AAD_BYTES)
            .order(ByteOrder.BIG_ENDIAN)
            .putInt(MAGIC)
            .put(FORMAT_VERSION)
            .put(credentialType)
            .putLong(value.getMostSignificantBits())
            .putLong(value.getLeastSignificantBits())
            .array();

        cipher.init(mode, key, parameter);
        cipher.updateAAD(additionalAuthenticatedData);
        return cipher;
    }

    private void validateKey(byte[] encryptionKey) {
        Objects.requireNonNull(encryptionKey, "Credential encryption key must not be null");

        if (encryptionKey.length != KEY_BYTES) {
            throw new IllegalArgumentException("Credential encryption key must contain 32 bytes");
        }
    }

}
