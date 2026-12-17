package com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh;

import com.lavyoung.ai.linkssh.execution.SshConnectionResult;
import com.lavyoung.ai.linkssh.execution.SshSessionId;
import com.lavyoung.ai.linkssh.execution.SshSessionManagement;
import com.lavyoung.ai.linkssh.execution.SshSessionStatus;
import com.lavyoung.ai.linkssh.host.HostId;
import com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh.request.ConnectSessionRequest;
import com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh.response.SessionStatusResponse;
import jakarta.validation.Valid;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

/**
 * 将 SSH 会话应用用例适配为 HTTP 接口。
 *
 * <p>当前与会话用例使用相同的 local-windows Profile。
 * 只操作运行中的会话，不修改主机配置或凭据。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
@RestController
@RequestMapping("/api/ssh-sessions")
@Profile("local-windows")
@RequiredArgsConstructor
public class SshSessionController {

    /**
     * 建立网络连接的最大等待时间。
     */
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);

    /**
     * 完成 SSH 身份认证的最大等待时间。
     */
    private static final Duration AUTHENTICATION_TIMEOUT = Duration.ofSeconds(10);

    /**
     * 等待底层 SSH 连接关闭的最大时间。
     */
    private static final Duration CLOSE_TIMEOUT = Duration.ofSeconds(5);

    /**
     * 提供 SSH 会话管理的公开应用能力。
     */
    @NonNull
    private final SshSessionManagement sessionManagement;

    /**
     * 根据已保存的主机配置建立新会话。
     *
     * @param request 通过校验的连接请求
     * @return 成功返回 HTTP 201 和会话状态，主机不存在返回 404，
     * 连接失败返回对应 HTTP 状态和安全问题描述
     */
    @PostMapping
    public ResponseEntity<?> connect(@Valid @RequestBody ConnectSessionRequest request) {
        SshSessionManagement.ConnectCommand command = new SshSessionManagement.ConnectCommand(
            SshSessionId.newId(),
            new HostId(request.hostId()),
            CONNECT_TIMEOUT,
            AUTHENTICATION_TIMEOUT
        );

        Optional<SshConnectionResult> result = sessionManagement.connect(command);
        if (result.isEmpty()) {
            return ResponseEntity.notFound().build();
        }

        return switch (result.orElseThrow()) {
            case SshConnectionResult.Connected connected ->
                ResponseEntity.created(URI.create("/api/ssh-sessions/" + connected.sessionId().value()))
                    .body(new SessionStatusResponse(
                        connected.sessionId().value(),
                        SshSessionStatus.CONNECTED.name()
                    ));

            case SshConnectionResult.Failed failed -> connectFailure(failed);
            case SshConnectionResult.ConfigurationRequired required -> {
                ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                    HttpStatus.CONFLICT, "Host configuration requires user action before connecting."
                );
                problem.setTitle("SSH configuration required");
                problem.setProperty("code", "EXECUTION.CONFIGURATION_REQUIRED");
                problem.setProperty("credentialRequired", required.credentialRequired());
                problem.setProperty("hostKeyTrustRequired", required.hostKeyTrustRequired());
                yield ResponseEntity.status(HttpStatus.CONFLICT)
                    .contentType(MediaType.APPLICATION_PROBLEM_JSON).body(problem);
            }
        };
    }

    /**
     * 查询当前进程中的 SSH 会话状态。
     *
     * @param sessionId 请求路径中的会话 UUID
     * @return 已注册会话返回 HTTP 200 和状态，不存在时返回 HTTP 404
     */
    @GetMapping("/{sessionId}")
    public ResponseEntity<SessionStatusResponse> findStatus(@PathVariable("sessionId") UUID sessionId) {
        return sessionManagement.findStatus(new SshSessionId(sessionId))
            .map(status -> new SessionStatusResponse(sessionId, status.name()))
            .map(ResponseEntity::ok)
            .orElseGet(() -> ResponseEntity.notFound().build());
    }

    /**
     * 断开指定 SSH 会话。
     *
     * <p>会话不存在或已经断开时同样返回 HTTP 204。
     * 未完成资源释放的异常继续向上传播，不伪报断开成功。</p>
     *
     * @param sessionId 请求路径中的会话 UUID
     * @return 断开用例完成后返回 HTTP 204
     */
    @DeleteMapping("/{sessionId}")
    public ResponseEntity<Void> disconnect(@PathVariable("sessionId") UUID sessionId) {
        sessionManagement.disconnect(new SshSessionId(sessionId), CLOSE_TIMEOUT);
        return ResponseEntity.noContent().build();
    }

    /**
     * 将已有连接失败分类映射为安全 HTTP 响应。
     *
     * @param failed 应用用例返回的连接失败结果
     * @return 不包含底层异常信息的问题响应
     */
    private ResponseEntity<ProblemDetail> connectFailure(SshConnectionResult.Failed failed) {
        HttpStatus status = switch (failed.failure()) {
            case CREDENTIAL_UNAVAILABLE, HOST_KEY_MISMATCH -> HttpStatus.CONFLICT;
            case AUTHENTICATION_FAILED -> HttpStatus.UNPROCESSABLE_CONTENT;
            case CONNECTION_TIMEOUT -> HttpStatus.GATEWAY_TIMEOUT;
            case HOST_UNREACHABLE -> HttpStatus.BAD_GATEWAY;
            case CLIENT_UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
            case UNEXPECTED_FAILURE -> HttpStatus.INTERNAL_SERVER_ERROR;
        };

        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, "SSH connection could not be established.");
        problem.setTitle("SSH connection failed");
        problem.setProperty("failure", failed.failure().name());
        problem.setProperty("sessionId", failed.sessionId().value());

        return ResponseEntity.status(status)
            .contentType(MediaType.APPLICATION_PROBLEM_JSON)
            .body(problem);
    }
}
