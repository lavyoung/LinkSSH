package com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh;

import com.lavyoung.ai.linkssh.execution.SshConnectionResult;
import com.lavyoung.ai.linkssh.execution.SshSessionId;
import com.lavyoung.ai.linkssh.execution.SshSessionManagement;
import com.lavyoung.ai.linkssh.execution.SshSessionStatus;
import com.lavyoung.ai.linkssh.host.HostId;
import com.lavyoung.ai.linkssh.interfaces.HttpProblems;
import com.lavyoung.ai.linkssh.interfaces.internal.rest.host.HostHttpProblems;
import com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh.request.ConnectSessionRequest;
import com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh.response.SessionStatusResponse;
import jakarta.validation.Valid;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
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
     * 提供 SSH 会话管理的公开应用能力。
     */
    @NonNull
    private final SshSessionManagement sessionManagement;

    @NonNull
    private final HttpProblems httpProblems;

    @NonNull
    private final SshTimeoutProperties timeouts;

    /**
     * 根据已保存的主机配置建立新会话。
     *
     * @param request 通过校验的连接请求
     * @return 成功返回 201 和会话状态，主机不存在返回 404，
     * 配置缺失或连接失败返回对应问题响应
     */
    @PostMapping
    public ResponseEntity<?> connect(@Valid @RequestBody ConnectSessionRequest request) {
        SshSessionManagement.ConnectCommand command = new SshSessionManagement.ConnectCommand(
            SshSessionId.newId(),
            new HostId(request.hostId()),
            timeouts.connect(),
            timeouts.authentication()
        );

        Optional<SshConnectionResult> result = sessionManagement.connect(command);
        if (result.isEmpty()) {
            return httpProblems.response(HostHttpProblems.NOT_FOUND);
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
                ProblemDetail problem = httpProblems.create(SshHttpProblems.CONFIGURATION_REQUIRED);
                problem.setProperty("credentialRequired", required.credentialRequired());
                problem.setProperty("hostKeyTrustRequired", required.hostKeyTrustRequired());
                yield httpProblems.responseBuilder(problem).build();
            }
        };
    }

    /**
     * 查询当前进程中的 SSH 会话状态。
     *
     * @param sessionId 请求路径中的会话 UUID
     * @return 已注册会话返回 200 和状态，不存在时返回 404
     */
    @GetMapping("/{sessionId}")
    public ResponseEntity<?> findStatus(@PathVariable("sessionId") UUID sessionId) {
        return sessionManagement.findStatus(new SshSessionId(sessionId))
            .map(status -> new SessionStatusResponse(sessionId, status.name()))
            .<ResponseEntity<?>>map(ResponseEntity::ok)
            .orElseGet(() -> httpProblems.response(SshHttpProblems.SESSION_NOT_FOUND));
    }

    /**
     * 断开指定 SSH 会话。
     *
     * <p>会话不存在或已经断开时同样返回 204。
     * 未完成资源释放的异常继续传播，不伪报断开成功。</p>
     *
     * @param sessionId 请求路径中的会话 UUID
     * @return 断开用例完成后返回 204
     */
    @DeleteMapping("/{sessionId}")
    public ResponseEntity<Void> disconnect(@PathVariable("sessionId") UUID sessionId) {
        sessionManagement.disconnect(new SshSessionId(sessionId), timeouts.close());
        return ResponseEntity.noContent().build();
    }

    /**
     * 将连接失败分类映射为对应 HTTP 状态及安全响应。
     *
     * @param failed 应用用例返回的连接失败结果
     * @return 包含失败分类及会话标识的问题响应
     */
    private ResponseEntity<ProblemDetail> connectFailure(SshConnectionResult.Failed failed) {
        SshHttpProblems definition = switch (failed.failure()) {
            case CREDENTIAL_UNAVAILABLE -> SshHttpProblems.CREDENTIAL_UNAVAILABLE;
            case HOST_KEY_MISMATCH -> SshHttpProblems.HOST_KEY_MISMATCH;
            case AUTHENTICATION_FAILED -> SshHttpProblems.AUTHENTICATION_FAILED;
            case CONNECTION_TIMEOUT -> SshHttpProblems.CONNECTION_TIMEOUT;
            case HOST_UNREACHABLE -> SshHttpProblems.HOST_UNREACHABLE;
            case CLIENT_UNAVAILABLE -> SshHttpProblems.CLIENT_UNAVAILABLE;
            case UNEXPECTED_FAILURE -> SshHttpProblems.UNEXPECTED_FAILURE;
        };

        ProblemDetail problem = httpProblems.create(definition);
        problem.setProperty("failure", failed.failure().name());
        problem.setProperty("sessionId", failed.sessionId().value());

        return httpProblems.responseBuilder(problem).build();
    }
}
