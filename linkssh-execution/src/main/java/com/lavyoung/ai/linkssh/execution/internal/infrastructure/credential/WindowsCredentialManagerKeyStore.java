package com.lavyoung.ai.linkssh.execution.internal.infrastructure.credential;

import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.CredentialStoreFailure;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.CredentialStoreUnavailableException;
import com.lavyoung.ai.linkssh.host.CredentialReference;
import com.sun.jna.*;
import com.sun.jna.platform.win32.Win32Exception;
import com.sun.jna.platform.win32.WinBase;
import com.sun.jna.platform.win32.WinError;
import com.sun.jna.ptr.PointerByReference;
import com.sun.jna.win32.StdCallLibrary;

import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;

/**
 * 使用 Windows 当前用户的 Credential Manager 保存独立 DEK。
 *
 * <p>每个凭据引用对应一个通用凭据条目，正文严格限制为 32 字节。
 * 命名空间由组合根注入，同一数据存储必须持续使用相同命名空间。</p>
 *
 * <p>实例内操作串行化。组合根仍须保证同一数据目录只有一个后端写入者，
 * 避免跨实例或跨进程的检查与创建竞争。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public final class WindowsCredentialManagerKeyStore implements CredentialEncryptionKeyStore {

    /**
     * AES-256 数据加密密钥的固定字节长度。
     */
    private static final int KEY_BYTES = 32;

    /**
     * Windows 通用凭据类型。
     */
    private static final int CRED_TYPE_GENERIC = 1;

    /**
     * 当前用户在本机后续登录会话中仍可读取条目。
     */
    private static final int CRED_PERSIST_LOCAL_MACHINE = 2;

    /**
     * Windows 通用凭据正文上限，用于限制清理范围。
     */
    private static final int MAX_BLOB_BYTES = 2560;

    /**
     * 应用专用条目名前缀，只包含非敏感命名信息。
     */
    private final String targetPrefix;

    /**
     * 当前实例使用的 Windows 原生函数绑定。
     */
    private final CredentialApi api;

    /**
     * 创建当前 Windows 用户的 DEK 存储适配器。
     *
     * @param namespace 稳定的应用命名空间，例如 com.lavyoung.ai.linkssh
     * @throws NullPointerException                当命名空间为 {@code null} 时抛出
     * @throws IllegalArgumentException            当命名空间格式非法时抛出
     * @throws CredentialStoreUnavailableException 当平台不支持或原生库加载失败时抛出
     */
    public WindowsCredentialManagerKeyStore(String namespace) {
        Objects.requireNonNull(namespace, "Credential namespace must not be null");

        if (!namespace.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")) {
            throw new IllegalArgumentException("Credential namespace has invalid format");
        }

        if (!Platform.isWindows()) {
            throw new CredentialStoreUnavailableException(CredentialStoreFailure.OPERATION_UNSUPPORTED);
        }

        this.targetPrefix = namespace + "/dek/";

        try {
            api = Native.load("Advapi32", CredentialApi.class);
        } catch (UnsatisfiedLinkError | RuntimeException t) {
            throw new CredentialStoreUnavailableException(CredentialStoreFailure.STORAGE_UNAVAILABLE, t);
        }
    }

    /**
     * 读取一份由调用方独占的 DEK 副本。
     *
     * @param reference 需要读取密钥的凭据引用
     * @return 独立的 32 字节数组；条目不存在时返回空结果
     * @throws NullPointerException                当引用为 {@code null} 时抛出
     * @throws CredentialStoreUnavailableException 当读取失败或已存条目非法时抛出
     */
    @Override
    public synchronized Optional<byte[]> find(CredentialReference reference) {
        Objects.requireNonNull(reference, "Credential reference must not be null");
        String target = targetPrefix + reference.value();
        PointerByReference result = new PointerByReference();

        if (!api.CredReadW(new WString(target), CRED_TYPE_GENERIC, 0, result)) {
            int errorCode = Native.getLastError();

            if (errorCode == WinError.ERROR_NOT_FOUND) {
                return Optional.empty();
            }

            throw nativeFailure(errorCode);
        }

        Pointer allocation = result.getValue();
        if (allocation == null) {
            throw new CredentialStoreUnavailableException(CredentialStoreFailure.INVALID_KEY);
        }

        NativeCredential credential = null;

        try {
            credential = new NativeCredential(allocation);

            if (credential.type != CRED_TYPE_GENERIC || credential.blobSize != KEY_BYTES || credential.blob == null) {
                throw new CredentialStoreUnavailableException(CredentialStoreFailure.INVALID_KEY);
            }

            return Optional.of(credential.blob.getByteArray(0, KEY_BYTES));
        } finally {
            try {
                if (credential != null && credential.blob != null && credential.blobSize > 0
                    && credential.blobSize <= MAX_BLOB_BYTES) {
                    credential.blob.setMemory(0, credential.blobSize, (byte) 0);
                }
            } finally {
                api.CredFree(allocation);
            }
        }
    }

    /**
     * 为尚未保存密钥的引用创建 DEK 条目。
     *
     * <p>输入数组仍由调用方管理，适配器只清理自身原生缓冲区。
     * 已有条目时报告失败，保留原密钥。</p>
     *
     * @param reference     新密钥所属的凭据引用
     * @param encryptionKey 需要保存的 32 字节 DEK
     * @throws NullPointerException                当任一参数为 {@code null} 时抛出
     * @throws IllegalArgumentException            当密钥长度不是 32 字节时抛出
     * @throws CredentialStoreUnavailableException 当条目已存在或原生写入失败时抛出
     */
    @Override
    public synchronized void create(CredentialReference reference, byte[] encryptionKey) {
        Objects.requireNonNull(reference, "Credential reference must not be null");
        Objects.requireNonNull(encryptionKey, "Credential key must not be null");
        String targetName = targetPrefix + reference.value();

        if (encryptionKey.length != KEY_BYTES) {
            throw new IllegalArgumentException("Credential key must contain 32 bytes");
        }

        Optional<byte[]> existing = find(reference);
        if (existing.isPresent()) {
            Arrays.fill(existing.orElseThrow(), (byte) 0);
            throw new CredentialStoreUnavailableException(CredentialStoreFailure.STORAGE_UNAVAILABLE,
                new IllegalStateException("Credential key already exists"));
        }

        try (Memory target = wideText(targetName); Memory username = wideText("LinkSSH");
             Memory blob = new Memory(KEY_BYTES)) {
            NativeCredential credential = new NativeCredential();

            try {
                blob.write(0, encryptionKey, 0, KEY_BYTES);

                credential.type = CRED_TYPE_GENERIC;
                credential.targetName = target;
                credential.blobSize = KEY_BYTES;
                credential.blob = blob;
                credential.persist = CRED_PERSIST_LOCAL_MACHINE;
                credential.userName = username;

                if (!api.CredWriteW(credential, 0)) {
                    int errorCode = Native.getLastError();
                    throw nativeFailure(errorCode);
                }
            } finally {
                blob.clear();
                target.clear();
                username.clear();
                credential.clear();
            }
        }
    }

    /**
     * 幂等删除指定引用的 DEK 条目。
     *
     * @param reference 需要删除密钥的凭据引用
     * @return 删除成功时返回 {@code true}；条目不存在时返回 {@code false}
     * @throws NullPointerException                当引用为 {@code null} 时抛出
     * @throws CredentialStoreUnavailableException 当原生删除失败时抛出
     */
    @Override
    public synchronized boolean delete(CredentialReference reference) {
        Objects.requireNonNull(reference, "Credential reference must not be null");
        String target = targetPrefix + reference.value();

        if (api.CredDeleteW(new WString(target), CRED_TYPE_GENERIC, 0)) {
            return true;
        }

        int errorCode = Native.getLastError();
        if (errorCode == WinError.ERROR_NOT_FOUND) {
            return false;
        }
        throw nativeFailure(errorCode);
    }

    private static Memory wideText(String value) {
        Memory memory = new Memory((long) (value.length() + 1) * Native.WCHAR_SIZE);
        memory.setWideString(0, value);
        return memory;
    }

    private static CredentialStoreUnavailableException nativeFailure(int errorCode) {
        CredentialStoreFailure reason = errorCode == WinError.ERROR_ACCESS_DENIED
            ? CredentialStoreFailure.ACCESS_DENIED
            : CredentialStoreFailure.STORAGE_UNAVAILABLE;

        return new CredentialStoreUnavailableException(reason, new Win32Exception(errorCode));
    }

    /**
     * 声明 Credential Manager 的 Unicode 原生函数。
     *
     * <p>public 可见性用于 JNA 反射访问，该声明仍属于模块 internal 实现。</p>
     */
    public interface CredentialApi extends StdCallLibrary {

        boolean CredReadW(WString targetName, int type, int flags, PointerByReference credential);

        boolean CredWriteW(NativeCredential credential, int flags);

        boolean CredDeleteW(WString targetName, int type, int flags);

        void CredFree(Pointer credential);
    }

    /**
     * 按 Windows CREDENTIALW 字段顺序映射原生结构。
     *
     * <p>所有指针均保留为 Pointer，避免自动将正文转换成字符串。</p>
     */
    @Structure.FieldOrder({
        "flags", "type", "targetName", "comment", "lastWritten",
        "blobSize", "blob", "persist", "attributeCount",
        "attributes", "targetAlias", "userName"
    })
    public static class NativeCredential extends Structure {
        /**
         * Windows 凭据标志，默认零。
         */
        public int flags;
        /**
         * 通用凭据类型。
         */
        public int type;
        /**
         * 非敏感条目名称的 Unicode 指针。
         */
        public Pointer targetName;
        /**
         * 可选说明，当前不使用。
         */
        public Pointer comment;
        /**
         * Windows 维护的最后写入时间。
         */
        public WinBase.FILETIME lastWritten = new WinBase.FILETIME();
        /**
         * 正文字节数量，本应用要求为 32。
         */
        public int blobSize;
        /**
         * DEK 正文指针。
         */
        public Pointer blob;
        /**
         * 条目持久化范围。
         */
        public int persist;
        /**
         * 扩展属性数量，当前为零。
         */
        public int attributeCount;
        /**
         * 扩展属性指针，当前不使用。
         */
        public Pointer attributes;
        /**
         * 可选目标别名，当前不使用。
         */
        public Pointer targetAlias;
        /**
         * 非敏感应用标签的 Unicode 指针。
         */
        public Pointer userName;

        /**
         * 创建供原生写入使用的结构。
         */
        public NativeCredential() {
        }

        /**
         * 读取 Windows 返回的原生结构。
         *
         * @param pointer 由 CredReadW 分配的结构地址
         */
        public NativeCredential(Pointer pointer) {
            super(pointer);
            read();
        }
    }
}
