package com.lavyoung.ai.linkssh.execution.internal.infrastructure.credential;

import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.CredentialStoreUnavailableException;
import com.lavyoung.ai.linkssh.host.CredentialReference;

import java.util.Optional;

/**
 * 定义本地凭据文件适配器访问平台数据加密密钥的内部契约。
 *
 * <p>每个凭据引用对应一份独立的 32 字节 DEK。实现负责访问平台安全存储，
 * 文件适配器负责密钥生成、凭据加解密及跨资源操作编排。</p>
 *
 * <p>同一引用的组合操作由文件适配器串行化，桌面装配还须保证同一数据目录
 * 只有一个后端写入者。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public interface CredentialEncryptionKeyStore {

    /**
     * 查找指定凭据引用对应的数据加密密钥。
     *
     * <p>成功时返回由调用方独占的新数组，长度必须为 32 字节。
     * 调用方负责在使用完成后清零，实现不得缓存返回的密钥数组。</p>
     *
     * @param reference 需要查找密钥的凭据引用
     * @return 独立的密钥副本；确认条目不存在时返回空结果
     * @throws NullPointerException                当凭据引用为 {@code null} 时抛出
     * @throws CredentialStoreUnavailableException 当平台存储不可用、
     *                                             访问被拒绝或已存密钥长度非法时抛出
     */
    Optional<byte[]> find(CredentialReference reference);

    /**
     * 为尚无密钥的凭据引用创建数据加密密钥条目。
     *
     * <p>实现必须在返回前完成必要复制，不得保留或清零调用方传入的数组。
     * 引用已有密钥时必须失败，防止覆盖仍被现有密文使用的密钥。</p>
     *
     * @param reference     新密钥所属的凭据引用
     * @param encryptionKey 长度为 32 字节的数据加密密钥
     * @throws NullPointerException                当引用或密钥为 {@code null} 时抛出
     * @throws IllegalArgumentException            当密钥长度不是 32 字节时抛出
     * @throws CredentialStoreUnavailableException 当平台存储无法完成创建，
     *                                             或引用已存在密钥时抛出
     */
    void create(CredentialReference reference, byte[] encryptionKey);

    /**
     * 删除指定凭据引用对应的数据加密密钥。
     *
     * <p>删除必须具备幂等性。文件适配器应在密文文件删除成功后调用本方法。</p>
     *
     * @param reference 需要删除密钥的凭据引用
     * @return 删除了已有条目时返回 {@code true}；条目不存在时返回 {@code false}
     * @throws NullPointerException                当凭据引用为 {@code null} 时抛出
     * @throws CredentialStoreUnavailableException 当平台存储无法完成删除时抛出
     */
    boolean delete(CredentialReference reference);
}
