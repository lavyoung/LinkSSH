package com.lavyoung.ai.linkssh.host.internal.application.port.outbound;

import com.lavyoung.ai.linkssh.host.HostId;
import com.lavyoung.ai.linkssh.host.internal.domain.Host;

import java.util.List;
import java.util.Optional;

/**
 * 定义 Host 上下文持久化主机聚合的出站端口。
 *
 * <p>应用层通过该端口保存、删除和查询主机聚合，基础设施适配器负责具体持久化。
 * 该端口不得暴露 JDBC、Spring Data 或数据库记录类型。</p>
 *
 * <p>密码、私钥和其他凭据正文不属于 {@link Host} 聚合，也不得通过该端口
 * 持久化。Repository 只能保存聚合中的 {@code CredentialReference}。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public interface HostRepository {

    /**
     * 保存主机聚合的当前状态。
     *
     * <p>主机标识不存在时创建持久化记录；已经存在时以相同标识原子更新。
     * 实现不得只写入部分字段，也不得改变聚合的主机标识。</p>
     *
     * @param host 需要保存的主机聚合
     * @throws NullPointerException 当主机聚合为 {@code null} 时抛出
     */
    void save(Host host);

    /**
     * 按主机标识幂等删除持久化配置。
     *
     * <p>实现应直接执行删除并依据受影响记录数返回结果，
     * 不通过先查询再删除判断存在性。</p>
     *
     * @param hostId 需要删除的主机标识
     * @return 实际删除记录时返回 {@code true}；记录不存在时返回 {@code false}
     * @throws NullPointerException 当主机标识为 {@code null} 时抛出
     */
    boolean deleteById(HostId hostId);

    /**
     * 根据主机标识查询主机聚合。
     *
     * @param hostId 需要查询的主机标识
     * @return 对应的主机聚合；不存在时返回空结果
     * @throws NullPointerException 当主机标识为 {@code null} 时抛出
     */
    Optional<Host> findById(HostId hostId);

    /**
     * 查询当前保存的全部主机。
     *
     * <p>没有保存任何主机时返回空集合，不返回 {@code null}。该方法不承诺结果
     * 顺序，排序属于应用查询用例的职责。</p>
     *
     * @return 当前保存的主机聚合，只读结果集合
     */
    List<Host> findAll();
}
