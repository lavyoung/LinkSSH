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
import com.lavyoung.ai.linkssh.interfaces.internal.rest.support.CallerSession;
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
 * <p>当前与会话用例使用相同的 desktop-local Profile。
 * 只操作运行中的会话，不修改主机配置或凭据。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
@RestController
@RequestMapping("/api/ssh-sessions")
@Profile("desktop-local")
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
     * 为当前可信调用者建立 SSH 连接。
     *
     * @param caller  从已认证 Principal 解析的调用者
     * @param request 通过校验的主机连接请求
     * @return 连接成功或对应的安全问题响应
     */
    @PostMapping
    public ResponseEntity<?> connect(CallerSession caller, @Valid @RequestBody ConnectSessionRequest request) {
        SshSessionManagement.ConnectCommand command = new SshSessionManagement.ConnectCommand(
            caller.sessionId(),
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

            case SshConnectionResult.Busy ignored -> httpProblems.response(SshHttpProblems.SESSION_BUSY);

            case SshConnectionResult.ConfigurationRequired required -> {
                ProblemDetail problem = httpProblems.create(SshHttpProblems.CONFIGURATION_REQUIRED);
                problem.setProperty("credentialRequired", required.credentialRequired());
                problem.setProperty("hostKeyTrustRequired", required.hostKeyTrustRequired());
                yield httpProblems.responseBuilder(problem).build();
            }
        };
    }

    /**
     * 查询当前调用者拥有的 SSH 连接。
     *
     * @param caller    当前可信调用者
     * @param sessionId 请求路径中的连接标识
     * @return 可访问时返回状态，否则统一返回 404
     */
    @GetMapping("/{sessionId}")
    public ResponseEntity<?> findStatus(CallerSession caller, @PathVariable("sessionId") UUID sessionId) {
        return sessionManagement.findStatus(caller.sessionId(), new SshSessionId(sessionId))
            .map(status -> new SessionStatusResponse(sessionId, status.name()))
            .<ResponseEntity<?>>map(ResponseEntity::ok)
            .orElseGet(() -> httpProblems.response(SshHttpProblems.SESSION_NOT_FOUND));
    }

    /**
     * 断开当前调用者拥有的连接。
     *
     * @param caller    当前可信调用者
     * @param sessionId 请求路径中的连接标识
     * @return 清理完成或无需操作时返回 204
     */
    @DeleteMapping("/{sessionId}")
    public ResponseEntity<Void> disconnect(CallerSession caller, @PathVariable("sessionId") UUID sessionId) {
        sessionManagement.disconnect(caller.sessionId(), new SshSessionId(sessionId), timeouts.close());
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
