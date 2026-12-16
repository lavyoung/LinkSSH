package com.lavyoung.ai.linkssh.interfaces.internal.rest.host;

import com.lavyoung.ai.linkssh.host.HostId;
import com.lavyoung.ai.linkssh.host.HostManagement;
import com.lavyoung.ai.linkssh.interfaces.internal.rest.host.request.HostConfigurationRequest;
import com.lavyoung.ai.linkssh.interfaces.internal.rest.host.response.CreateHostResponse;
import com.lavyoung.ai.linkssh.interfaces.internal.rest.host.response.HostResponse;
import jakarta.validation.Valid;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.List;
import java.util.UUID;

/**
 * 将主机配置管理应用用例适配为 HTTP 接口。
 *
 * <p>负责请求转换、调用公开用例及映射 HTTP 响应。
 * 不直接访问数据库、凭据存储或 SSH 客户端。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
@RestController
@RequestMapping("/api/hosts")
@RequiredArgsConstructor
public class HostController {

    /**
     * 提供主机配置管理的公开应用能力。
     */
    @NonNull
    private final HostManagement hostManagement;

    /**
     * 创建并保存主机配置。
     *
     * @param request 通过格式校验的主机配置
     * @return HTTP 201、新主机标识和详情地址
     */
    @PostMapping
    public ResponseEntity<CreateHostResponse> create(@Valid @RequestBody HostConfigurationRequest request) {
        HostId hostId = hostManagement.create(request.toCreateCommand());
        URI location = URI.create("/api/hosts/" + hostId.value());
        return ResponseEntity.created(location)
            .body(new CreateHostResponse(hostId.value()));
    }

    /**
     * 完整更新指定主机的配置。
     *
     * @param hostId  请求路径中的主机 UUID
     * @param request 通过格式校验的完整主机配置
     * @return 更新成功返回 HTTP 204，主机不存在返回 HTTP 404
     */
    @PutMapping("/{hostId}")
    public ResponseEntity<Void> update(@PathVariable("hostId") UUID hostId,
                                       @Valid @RequestBody HostConfigurationRequest request) {
        boolean updated = hostManagement.update(
            request.toUpdateCommand(new HostId(hostId))
        );

        if (!updated) {
            return ResponseEntity.notFound().build();
        }

        return ResponseEntity.noContent().build();
    }

    /**
     * 删除指定主机的配置记录。
     *
     * <p>不隐式删除凭据或关闭活动会话。</p>
     *
     * @param hostId 请求路径中的主机 UUID
     * @return 实际删除返回 HTTP 204，主机不存在返回 HTTP 404
     */
    @DeleteMapping("/{hostId}")
    public ResponseEntity<Void> delete(@PathVariable("hostId") UUID hostId) {
        boolean deleted = hostManagement.delete(new HostId(hostId));

        if (!deleted) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.noContent().build();
    }

    /**
     * 查询全部已保存的主机配置。
     *
     * @return 主机响应列表，没有主机时返回空列表
     */
    @GetMapping
    public List<HostResponse> findAll() {
        return hostManagement.findAll().stream()
            .map(HostResponse::from)
            .toList();
    }

    /**
     * 根据主机标识查询配置详情。
     *
     * @param hostId 请求路径中的主机 UUID
     * @return 主机存在时返回 HTTP 200 和详情，不存在时返回 HTTP 404
     */
    @GetMapping("/{hostId}")
    public ResponseEntity<HostResponse> findById(@PathVariable("hostId") UUID hostId) {
        return hostManagement.findById(new HostId(hostId))
            .map(HostResponse::from)
            .map(ResponseEntity::ok)
            .orElseGet(() -> ResponseEntity.notFound().build());
    }
}
