package com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh;

import com.lavyoung.ai.linkssh.execution.SshHostKeyManagement;
import com.lavyoung.ai.linkssh.host.HostId;
import com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh.request.ConfirmHostKeyRequest;
import com.lavyoung.ai.linkssh.interfaces.internal.rest.support.HttpProblems;
import jakarta.validation.Valid;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.Optional;
import java.util.UUID;

/**
 * 将首次服务器身份确认适配为 HTTP 接口。
 *
 * <p>调用者会话来自认证入口，服务器身份来自后端保存的探测记录。
 * 不接受客户端直接指定可信指纹，不自动覆盖已有信任。</p>
 *
 * <p>当前沿用已完成本地认证装配的 local-windows Profile。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
@RestController
@RequestMapping("/api/hosts/{hostId}/host-key")
@Profile("local-windows")
@RequiredArgsConstructor
public class SshHostKeyController {

    /**
     * 提供服务器身份探测与受控确认的公开应用能力。
     */
    @NonNull
    private final SshHostKeyManagement hostKeyManagement;

    /**
     * 确认当前调用者此前探测到的服务器身份。
     *
     * @param hostId 请求路径指定的主机配置标识
     * @param request 仅包含后端签发确认标识的请求
     * @param principal 认证入口提供的调用者身份
     * @return 成功返回 204，身份无效返回 401，主机不存在返回 404，
     * 确认失效、配置变化或公钥冲突返回 409
     * @throws RuntimeException 当配置保存等发生未预期故障时保留异常向上传播
     */
    @PostMapping(value = "/confirm", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> confirm(
        @PathVariable("hostId") UUID hostId,
        @Valid @RequestBody ConfirmHostKeyRequest request,
        Principal principal) {

        Optional<UUID> callerSessionId = callerSessionId(principal);
        if (callerSessionId.isEmpty()) {
            return confirmationFailure(HttpStatus.UNAUTHORIZED, "LOCAL_API.UNAUTHORIZED");
        }

        SshHostKeyManagement.ConfirmCommand command =
            new SshHostKeyManagement.ConfirmCommand(
                callerSessionId.orElseThrow(),
                new HostId(hostId),
                request.confirmationId()
            );

        return switch (hostKeyManagement.confirm(command)) {
            case CONFIRMED -> ResponseEntity.noContent().build();

            case HOST_NOT_FOUND ->
                confirmationFailure(HttpStatus.NOT_FOUND, "HOST.NOT_FOUND");

            case INVALID_CONFIRMATION ->
                confirmationFailure(HttpStatus.CONFLICT, "EXECUTION.HOST_KEY_CONFIRMATION_INVALID");

            case ENDPOINT_CHANGED ->
                confirmationFailure(HttpStatus.CONFLICT, "EXECUTION.HOST_KEY_ENDPOINT_CHANGED");

            case HOST_KEY_CONFLICT ->
                confirmationFailure(HttpStatus.CONFLICT, "EXECUTION.HOST_KEY_CONFLICT");
        };
    }

    /**
     * 从认证入口提供的身份提取当前本地会话标识。
     *
     * <p>令牌已由前置过滤器验证，此处只适配其提供的身份格式。</p>
     *
     * @param principal 认证入口提供的调用者身份
     * @return 身份有效时返回会话 UUID，否则返回空
     */
    private static Optional<UUID> callerSessionId(Principal principal) {
        if (principal == null) {
            return Optional.empty();
        }

        String name = principal.getName();
        if (name == null || name.length() != 36) {
            return Optional.empty();
        }

        try {
            UUID sessionId = UUID.fromString(name);
            return sessionId.toString().equalsIgnoreCase(name)
                ? Optional.of(sessionId)
                : Optional.empty();
        } catch (IllegalArgumentException invalidIdentity) {
            return Optional.empty();
        }
    }

    /**
     * 使用统一组件构造确认用例的问题响应。
     *
     * @param status 确认结果对应的 HTTP 状态
     * @param code 代码中定义的稳定错误码
     * @return 使用确认用例受控文案的问题响应
     */
    private static ResponseEntity<ProblemDetail> confirmationFailure(
        HttpStatus status, String code) {

        ProblemDetail problem = HttpProblems.create(
            status,
            "SSH host key confirmation rejected",
            "SSH host key confirmation could not be completed.",
            code
        );

        ResponseEntity.HeadersBuilder<?> response = HttpProblems.responseBuilder(problem);
        if (status == HttpStatus.UNAUTHORIZED) {
            response.header(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        }

        return response.build();
    }
}
