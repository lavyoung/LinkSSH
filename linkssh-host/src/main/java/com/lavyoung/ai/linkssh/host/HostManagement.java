package com.lavyoung.ai.linkssh.host;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 提供主机配置管理和连接准备查询。
 *
 * <p>普通配置编辑、凭据关联和服务器信任属于不同操作。
 * 本门面不接收或返回凭据正文。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public interface HostManagement {

    /**
     * 离线创建主机配置，不关联凭据或授予信任。
     *
     * @param command 配置创建命令
     * @return 新主机标识
     * @throws NullPointerException     当命令或必需字段为空时抛出
     * @throws IllegalArgumentException 当配置不合法时抛出
     */
    HostId create(CreateCommand command);

    /**
     * 修改普通配置，地址或端口变化时清除旧信任。
     *
     * @param command 配置更新命令
     * @return 主机存在并成功更新时为 true
     * @throws NullPointerException     当命令或必需字段为空时抛出
     * @throws IllegalArgumentException 当配置不合法时抛出
     */
    boolean update(UpdateCommand command);

    /**
     * 删除主机配置，不隐式删除凭据或关闭会话。
     *
     * @param hostId 主机标识
     * @return 实际删除时为 true，不存在时为 false
     * @throws NullPointerException 当标识为空时抛出
     */
    boolean delete(HostId hostId);

    /**
     * 查询主机配置详情。
     *
     * @param hostId 主机标识
     * @return 配置详情，不存在时为空
     * @throws NullPointerException 当标识为空时抛出
     */
    Optional<Details> findById(HostId hostId);

    /**
     * 查询全部配置。
     *
     * @return 不可修改的配置列表，无数据时为空列表
     */
    List<Details> findAll();

    /**
     * 查询一次连接所需的配置准备结果。
     *
     * <p>不建立网络连接，也不检查外部凭据存储是否可用。</p>
     *
     * @param hostId 主机标识
     * @return 完整目标或待配置条件；主机不存在时为空
     * @throws NullPointerException 当标识为空时抛出
     */
    Optional<ConnectionPreparation> prepareConnection(HostId hostId);

    /**
     * 创建普通配置的命令。
     *
     * @param displayName 显示名称
     * @param endpoint    地址、端口和用户名
     */
    record CreateCommand(String displayName, SshEndpoint endpoint) {
    }

    /**
     * 更新普通配置的命令。
     *
     * @param hostId      目标主机标识
     * @param displayName 新显示名称
     * @param endpoint    新地址、端口和用户名
     */
    record UpdateCommand(HostId hostId, String displayName, SshEndpoint endpoint) {
    }

    /**
     * 面向列表和详情展示的配置快照。
     *
     * <p>准备状态根据配置派生，不额外持久化，也不代表在线或认证成功。</p>
     *
     * @param hostId               主机标识
     * @param displayName          显示名称
     * @param endpoint             地址、端口和用户名
     * @param credentialConfigured 是否已经关联凭据
     * @param hostKeyTrusted       是否已经确认服务器身份
     */
    record Details(
        HostId hostId,
        String displayName,
        SshEndpoint endpoint,
        boolean credentialConfigured,
        boolean hostKeyTrusted
    ) {
    }

    /**
     * 表达配置已齐备或仍需用户补齐条件。
     */
    sealed interface ConnectionPreparation permits Ready, Pending {
    }

    /**
     * 表示配置具备连接条件。
     *
     * @param target 不包含凭据正文的完整连接目标
     */
    record Ready(SshConnectionTarget target) implements ConnectionPreparation {
        /**
         * 创建完整目标结果。
         *
         * @throws NullPointerException 当目标为空时抛出
         */
        public Ready {
            Objects.requireNonNull(target, "Connection target must not be null");
        }
    }

    /**
     * 表示连接前仍有条件需要完成。
     *
     * @param credentialRequired   是否需要关联凭据
     * @param hostKeyTrustRequired 是否需要确认服务器身份
     */
    record Pending(
        boolean credentialRequired,
        boolean hostKeyTrustRequired
    ) implements ConnectionPreparation {
        /**
         * 创建待配置结果。
         *
         * @throws IllegalArgumentException 当没有任何缺失条件时抛出
         */
        public Pending {
            if (!credentialRequired && !hostKeyTrustRequired) {
                throw new IllegalArgumentException(
                    "Pending connection must have a missing requirement"
                );
            }
        }
    }
}
