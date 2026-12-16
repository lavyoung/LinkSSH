package com.lavyoung.ai.linkssh.host;

import java.util.List;
import java.util.Optional;

/**
 * 定义主机配置管理的公开应用门面。
 *
 * <p>该门面聚合同一 Host 聚合、同一持久化边界下的创建、修改、删除和查询能力。
 * 入站适配器只能通过该接口管理主机，不得直接访问内部聚合或 Repository。</p>
 *
 * <p>所有命令和查询结果只保存凭据引用，不保存密码、私钥、Token 或其他凭据正文。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public interface HostManagement {

    /**
     * 创建并持久化一台新的 SSH 主机。
     *
     * @param command 创建主机所需的完整命令
     * @return 新创建主机的稳定标识
     * @throws NullPointerException     当命令或必需字段为 {@code null} 时抛出
     * @throws IllegalArgumentException 当名称或连接参数不合法时抛出
     */
    HostId create(CreateCommand command);

    /**
     * 修改并保存指定主机的完整配置。
     *
     * @param command 修改主机所需的完整命令
     * @return 主机存在并成功保存时返回 {@code true}；不存在时返回 {@code false}
     * @throws NullPointerException     当命令或必需字段为 {@code null} 时抛出
     * @throws IllegalArgumentException 当名称或连接参数不合法时抛出
     */
    boolean update(UpdateCommand command);

    /**
     * 幂等删除指定主机的持久化配置。
     *
     * <p>仅删除配置记录，不隐式删除凭据或断开运行中的 SSH 会话。</p>
     *
     * @param hostId 需要删除配置的主机标识
     * @return 实际删除配置时返回 {@code true}；配置不存在时返回 {@code false}
     * @throws NullPointerException 当主机标识为 {@code null} 时抛出
     */
    boolean delete(HostId hostId);

    /**
     * 根据主机标识查询主机详情。
     *
     * @param hostId 需要查询的主机标识
     * @return 对应的主机详情；主机不存在时返回空结果
     * @throws NullPointerException 当主机标识为 {@code null} 时抛出
     */
    Optional<Details> findById(HostId hostId);

    /**
     * 查询当前保存的全部主机详情。
     *
     * <p>没有保存任何主机时返回空集合。返回集合不可修改，结果顺序由
     * Repository 当前实现决定。</p>
     *
     * @return 当前保存的主机详情
     */
    List<Details> findAll();

    /**
     * 创建一台 SSH 主机的应用命令。
     *
     * @param displayName                用户可识别的主机名称
     * @param hostname                   主机名、IPv4 地址或 IPv6 地址
     * @param port                       SSH 服务端口
     * @param username                   SSH 登录用户名
     * @param credentialReference        受控凭据存储中的凭据引用
     * @param expectedHostKeyFingerprint 连接时必须匹配的主机公钥指纹
     */
    record CreateCommand(
        String displayName,
        String hostname,
        int port,
        String username,
        CredentialReference credentialReference,
        SshHostKeyFingerprint expectedHostKeyFingerprint
    ) {
    }

    /**
     * 修改一台已有 SSH 主机配置的应用命令。
     *
     * @param hostId                     需要修改的主机标识
     * @param displayName                新的主机显示名称
     * @param hostname                   新的主机名、IPv4 地址或 IPv6 地址
     * @param port                       新的 SSH 服务端口
     * @param username                   新的 SSH 登录用户名
     * @param credentialReference        新的凭据引用
     * @param expectedHostKeyFingerprint 新的预期主机公钥指纹
     */
    record UpdateCommand(
        HostId hostId,
        String displayName,
        String hostname,
        int port,
        String username,
        CredentialReference credentialReference,
        SshHostKeyFingerprint expectedHostKeyFingerprint
    ) {
    }

    /**
     * 供入站适配器和其他模块读取的不可变主机详情。
     *
     * @param hostId                     主机的稳定标识
     * @param displayName                用户可识别的主机名称
     * @param hostname                   主机名、IPv4 地址或 IPv6 地址
     * @param port                       SSH 服务端口
     * @param username                   SSH 登录用户名
     * @param credentialReference        受控凭据存储中的凭据引用
     * @param expectedHostKeyFingerprint 连接时必须匹配的主机公钥指纹
     */
    record Details(
        HostId hostId,
        String displayName,
        String hostname,
        int port,
        String username,
        CredentialReference credentialReference,
        SshHostKeyFingerprint expectedHostKeyFingerprint
    ) {
    }
}
