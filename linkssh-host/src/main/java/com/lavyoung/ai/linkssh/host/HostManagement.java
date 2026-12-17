package com.lavyoung.ai.linkssh.host;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 提供主机配置、凭据关联、服务器信任和连接准备查询。
 *
 * <p>普通编辑、凭据关联与信任确认分别执行。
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
     * 将已保存的凭据关联到录入时指定的主机配置。
     *
     * <p>相同引用重复关联视为成功，不覆盖另一份已关联凭据。
     * 不验证凭据正文，不授予服务器信任，也不建立连接。</p>
     *
     * @param command 主机、录入时的目标快照及凭据引用
     * @return 关联结果
     * @throws NullPointerException 当命令或必需字段为空时抛出
     * @throws RuntimeException     当持久化操作失败时继续传播
     */
    CredentialAssociationResult associateCredential(AssociateCredentialCommand command);

    /**
     * 保存已经完成受控确认的服务器身份。
     *
     * <p>调用方必须先校验确认记录的调用者、主机、有效期和单次消费。
     * 算法与指纹必须来自后端探测记录，不能直接信任客户端提交的值。</p>
     *
     * <p>本用例再次核对配置快照。相同信任重复确认视为成功，
     * 不覆盖另一份已经保存的服务器信任。</p>
     *
     * @param command 主机、探测时的配置及已经确认的公钥身份
     * @return 信任保存结果
     * @throws NullPointerException     当命令或必需字段为空时抛出
     * @throws IllegalArgumentException 当密钥类型为空白时抛出
     * @throws RuntimeException         当持久化操作失败时继续传播
     */
    HostKeyConfirmationResult confirmHostKey(ConfirmHostKeyCommand command);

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
     * 关联已经保存的凭据。
     *
     * @param hostId              需要关联的主机标识
     * @param expectedEndpoint    用户录入凭据时对应的配置快照
     * @param credentialReference 本次关联的已保存凭据引用
     */
    record AssociateCredentialCommand(HostId hostId, SshEndpoint expectedEndpoint,
                                      CredentialReference credentialReference) {

        /**
         * 创建完整的关联命令。
         *
         * @throws NullPointerException 当任一参数为空时抛出
         */
        public AssociateCredentialCommand {
            Objects.requireNonNull(hostId, "Host id must not be null");
            Objects.requireNonNull(expectedEndpoint, "Expected endpoint must not be null");
            Objects.requireNonNull(credentialReference, "Credential reference must not be null");
        }
    }

    /**
     * 表达凭据关联的业务结果，不包含存储故障。
     */
    enum CredentialAssociationResult {
        /**
         * 已关联，或者同一引用已经关联。
         */
        ASSOCIATED,
        /**
         * 主机已不存在。
         */
        HOST_NOT_FOUND,
        /**
         * 地址、端口或用户名已与录入时不同。
         */
        ENDPOINT_CHANGED,
        /**
         * 已关联另一份凭据，需要独立的显式替换流程。
         */
        CREDENTIAL_ALREADY_CONFIGURED
    }

    /**
     * 将已经完成受控确认的公钥身份交给 Host 保存。
     *
     * @param hostId           被确认的主机标识
     * @param expectedEndpoint 探测时的完整配置快照
     * @param keyAlgorithm     探测得到的真实公钥类型
     * @param fingerprint      用户已经确认的公钥指纹
     */
    record ConfirmHostKeyCommand(HostId hostId, SshEndpoint expectedEndpoint, String keyAlgorithm,
                                 SshHostKeyFingerprint fingerprint) {

        /**
         * 创建完整的信任保存命令。
         *
         * @throws NullPointerException     当任一参数为空时抛出
         * @throws IllegalArgumentException 当密钥类型为空白时抛出
         */
        public ConfirmHostKeyCommand {
            Objects.requireNonNull(hostId, "Host id must not be null");
            Objects.requireNonNull(expectedEndpoint, "Expected endpoint must not be null");
            Objects.requireNonNull(keyAlgorithm, "Host key algorithm must not be null");
            Objects.requireNonNull(fingerprint, "Host key fingerprint must not be null");

            keyAlgorithm = keyAlgorithm.strip();
            if (keyAlgorithm.isEmpty()) {
                throw new IllegalArgumentException("Host key algorithm must not be blank");
            }
        }
    }

    /**
     * 表达信任保存的业务结果，不包含数据库故障。
     */
    enum HostKeyConfirmationResult {
        /**
         * 已保存，或者相同的服务器身份已经受信任。
         */
        CONFIRMED,
        /**
         * 主机已不存在。
         */
        HOST_NOT_FOUND,
        /**
         * 当前配置已经与探测时不同，需要重新探测确认。
         */
        ENDPOINT_CHANGED,
        /**
         * 已信任另一把公钥，需要独立的显式重新信任流程。
         */
        HOST_KEY_CONFLICT
    }

    /**
     * 面向列表和详情展示的配置快照。
     *
     * <p>准备状态根据配置派生，不额外持久化，
     * 也不代表在线或认证成功。</p>
     *
     * @param hostId               主机标识
     * @param displayName          显示名称
     * @param endpoint             地址、端口和用户名
     * @param credentialConfigured 是否已经关联凭据
     * @param hostKeyTrusted       是否已经确认服务器身份
     */
    record Details(HostId hostId, String displayName, SshEndpoint endpoint, boolean credentialConfigured,
                   boolean hostKeyTrusted) {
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
    record Pending(boolean credentialRequired, boolean hostKeyTrustRequired) implements ConnectionPreparation {

        /**
         * 创建待配置结果。
         *
         * @throws IllegalArgumentException 当没有任何缺失条件时抛出
         */
        public Pending {
            if (!credentialRequired && !hostKeyTrustRequired) {
                throw new IllegalArgumentException("Pending connection must have a missing requirement");
            }
        }
    }
}
