package com.lavyoung.ai.linkssh.execution.internal.infrastructure.credential;


import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.CredentialStoreUnavailableException;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.CredentialStoreFailure;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.PasswordCredentialMaterial;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.PrivateKeyCredentialMaterial;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshCredentialMaterial;

import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Objects;

/**
 * 编解码凭据文件中经过加密保护的二进制正文。
 *
 * <p>正文使用大端序。字符字段保存字符数量和逐个编码的 Java char，
 * 私钥字段保存字节数量和原始字节。</p>
 *
 * <p>编码结果和解码输入都包含明文秘密，调用方必须在使用完成后清零。
 * 本类负责清理自己创建的临时凭据副本。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
final class CredentialPayloadCodec {

    /**
     * 密码凭据在文件格式中的稳定类型编号。
     */
    static final byte PASSWORD_TYPE = 1;

    /**
     * 私钥凭据在文件格式中的稳定类型编号。
     */
    static final byte PRIVATE_KEY_TYPE = 2;

    /**
     * 密码和私钥口令允许的最大 Java char 数量。
     */
    private static final int MAX_SECRET_CHARS = 16_384;

    /**
     * 私钥正文允许的最大字节数量。
     */
    private static final int MAX_PRIVATE_KEY_BYTES = 1024 * 1024;

    /**
     * 私钥和最大口令组合后允许的最大正文长度。
     */
    static final int MAX_PAYLOAD_BYTES = Integer.BYTES * 2 + MAX_PRIVATE_KEY_BYTES + MAX_SECRET_CHARS * Character.BYTES;

    /**
     * 取得凭据材料对应的稳定文件类型编号。
     *
     * @param material 需要识别类型的凭据材料
     * @return 密码或私钥凭据的类型编号
     * @throws NullPointerException 当凭据材料为 {@code null} 时抛出
     */
    byte typeOf(SshCredentialMaterial material) {
        Objects.requireNonNull(material, "Credential material must not be null");
        return switch (material) {
            case PasswordCredentialMaterial ignored -> PASSWORD_TYPE;
            case PrivateKeyCredentialMaterial ignored -> PRIVATE_KEY_TYPE;
        };
    }

    /**
     * 将凭据材料编码为一份独立的明文正文。
     *
     * <p>调用方负责清零返回数组，并负责关闭原始凭据材料。</p>
     *
     * @param material 需要编码的短生命周期凭据材料
     * @return 由调用方独占的明文正文
     * @throws NullPointerException     当凭据材料为 {@code null} 时抛出
     * @throws IllegalStateException    当凭据材料已经关闭时抛出
     * @throws IllegalArgumentException 当字段超过格式上限时抛出
     */
    byte[] encode(SshCredentialMaterial material) {
        Objects.requireNonNull(material, "Credential material must not be null");
        return switch (material) {
            case PasswordCredentialMaterial password -> encodePassword(password);
            case PrivateKeyCredentialMaterial privateKey -> encodePrivateKey(privateKey);
        };
    }

    /**
     * 根据文件头中的类型还原凭据材料。
     *
     * <p>本方法应在外层文件完成认证解密后调用。输入数组仍由调用方持有并清零，
     * 返回的凭据材料由调用方使用并关闭。</p>
     *
     * @param credentialType 文件头中经过认证的凭据类型
     * @param payload        经过认证解密的明文正文
     * @return 新的、由调用方独占的凭据材料
     * @throws NullPointerException                当正文为 {@code null} 时抛出
     * @throws CredentialStoreUnavailableException 当类型未知、正文截断、
     *                                             字段长度非法或存在尾随数据时抛出
     */
    SshCredentialMaterial decode(byte credentialType, byte[] payload) {
        Objects.requireNonNull(payload, "Credential payload must not be null");
        if (payload.length > MAX_PAYLOAD_BYTES) {
            throw new CredentialStoreUnavailableException(CredentialStoreFailure.INVALID_FORMAT);
        }
        ByteBuffer buffer = ByteBuffer.wrap(payload).order(ByteOrder.BIG_ENDIAN);
        try {
            return switch (credentialType) {
                case PASSWORD_TYPE -> decodePassword(buffer);
                case PRIVATE_KEY_TYPE -> decodePrivateKey(buffer);
                default -> throw new CredentialStoreUnavailableException(CredentialStoreFailure.INVALID_FORMAT);
            };
        } catch (BufferUnderflowException e) {
            throw new CredentialStoreUnavailableException(CredentialStoreFailure.INVALID_FORMAT, e);
        }
    }

    static boolean isSupportedType(byte credentialType) {
        return credentialType == CredentialPayloadCodec.PASSWORD_TYPE || credentialType == CredentialPayloadCodec.PRIVATE_KEY_TYPE;
    }

    private byte[] encodePassword(PasswordCredentialMaterial material) {
        char[] copyPassword = material.copyPassword();
        try {
            validateCharacterCount(copyPassword.length);
            ByteBuffer buffer = ByteBuffer.allocate(Integer.BYTES + copyPassword.length * Character.BYTES)
                .order(ByteOrder.BIG_ENDIAN);
            writeCharacters(buffer, copyPassword);
            return buffer.array();
        } finally {
            Arrays.fill(copyPassword, '\0');
        }
    }

    private byte[] encodePrivateKey(PrivateKeyCredentialMaterial material) {
        byte[] privateKey = material.copyPrivateKey();
        char[] passphrase = null;
        try {
            passphrase = material.copyPassphrase();
            if (privateKey.length > MAX_PRIVATE_KEY_BYTES) {
                throw new IllegalArgumentException("Private key exceeds format limit");
            }
            validateCharacterCount(passphrase.length);
            int payloadLength = Integer.BYTES * 2 + privateKey.length + passphrase.length * Character.BYTES;
            ByteBuffer buffer = ByteBuffer.allocate(payloadLength).order(ByteOrder.BIG_ENDIAN);
            buffer.putInt(privateKey.length);
            buffer.put(privateKey);
            writeCharacters(buffer, passphrase);
            return buffer.array();
        } finally {
            Arrays.fill(privateKey, (byte) 0);
            if (passphrase != null) {
                Arrays.fill(passphrase, '\0');
            }
        }
    }

    private SshCredentialMaterial decodePassword(ByteBuffer buffer) {
        char[] password = readCharacters(buffer);
        try {
            requireEndOfPayload(buffer);
            return new PasswordCredentialMaterial(password);
        } finally {
            Arrays.fill(password, '\0');
        }
    }

    private SshCredentialMaterial decodePrivateKey(ByteBuffer buffer) {
        int privateKeyLength = readLength(buffer, MAX_PRIVATE_KEY_BYTES, Byte.BYTES);
        if (privateKeyLength == 0) {
            throw new CredentialStoreUnavailableException(CredentialStoreFailure.INVALID_FORMAT);
        }
        byte[] privateKey = new byte[privateKeyLength];
        char[] passphrase = null;
        try {
            buffer.get(privateKey);
            passphrase = readCharacters(buffer);
            requireEndOfPayload(buffer);
            return new PrivateKeyCredentialMaterial(privateKey, passphrase);
        } finally {
            Arrays.fill(privateKey, (byte) 0);
            if (passphrase != null) {
                Arrays.fill(passphrase, '\0');
            }
        }
    }

    private char[] readCharacters(ByteBuffer buffer) {
        int characterCount = readLength(buffer, MAX_SECRET_CHARS, Character.BYTES);
        char[] characters = new char[characterCount];
        for (int index = 0; index < characterCount; index++) {
            characters[index] = buffer.getChar();
        }
        return characters;
    }

    private int readLength(ByteBuffer buffer, int maximum, int bytesPerElement) {
        int length = buffer.getInt();
        if (length < 0 || length > maximum || length > buffer.remaining() / bytesPerElement) {
            throw new CredentialStoreUnavailableException(CredentialStoreFailure.INVALID_FORMAT);
        }
        return length;
    }

    private void writeCharacters(ByteBuffer buffer, char[] characters) {
        buffer.putInt(characters.length);
        for (char character : characters) {
            buffer.putChar(character);
        }
    }

    private void validateCharacterCount(int characterCount) {
        if (characterCount > MAX_SECRET_CHARS) {
            throw new IllegalArgumentException("Secret character count exceeds format limit");
        }
    }

    private void requireEndOfPayload(ByteBuffer buffer) {
        if (buffer.hasRemaining()) {
            throw new CredentialStoreUnavailableException(CredentialStoreFailure.INVALID_FORMAT);
        }
    }
}
