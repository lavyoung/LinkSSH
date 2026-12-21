package com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh;

import com.lavyoung.ai.linkssh.execution.SshHostKeyManagement;
import com.lavyoung.ai.linkssh.host.HostId;
import com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh.request.ConfirmHostKeyRequest;
import com.lavyoung.ai.linkssh.interfaces.internal.rest.support.CallerSession;
import com.lavyoung.ai.linkssh.interfaces.internal.rest.support.HttpProblems;
import jakarta.validation.Valid;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

/**
 * 将首次服务器身份确认适配为 HTTP 接口。
 *
 * <p>调用者会话由统一参数解析器提供，服务器身份来自后端保存的探测记录。
 * 不接受客户端直接指定可信指纹，不自动覆盖已有信任。</p>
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
     * @param hostId  请求路径指定的主机配置标识
     * @param request 仅包含后端签发确认标识的请求
     * @param caller  统一解析器提供的已认证会话
     * @return 成功返回 204，主机不存在返回 404，
     * 确认失效、配置变化或公钥冲突返回 409
     * @throws RuntimeException 当配置保存等发生未预期故障时保留异常向上传播
     */
    @PostMapping(value = "/confirm", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> confirm(@PathVariable("hostId") UUID hostId, @Valid @RequestBody ConfirmHostKeyRequest request, CallerSession caller) {

        SshHostKeyManagement.ConfirmCommand command = new SshHostKeyManagement.ConfirmCommand(caller.sessionId(), new HostId(hostId), request.confirmationId());

        return switch (hostKeyManagement.confirm(command)) {
            case CONFIRMED -> ResponseEntity.noContent().build();
            case HOST_NOT_FOUND -> confirmationFailure(HttpStatus.NOT_FOUND, "HOST.NOT_FOUND");
            case INVALID_CONFIRMATION ->
                confirmationFailure(HttpStatus.CONFLICT, "EXECUTION.HOST_KEY_CONFIRMATION_INVALID");
            case ENDPOINT_CHANGED -> confirmationFailure(HttpStatus.CONFLICT, "EXECUTION.HOST_KEY_ENDPOINT_CHANGED");
            case HOST_KEY_CONFLICT -> confirmationFailure(HttpStatus.CONFLICT, "EXECUTION.HOST_KEY_CONFLICT");
        };
    }

    /**
     * 使用统一组件构造确认用例的问题响应。
     *
     * @param status 确认结果对应的 HTTP 状态
     * @param code   代码中定义的稳定错误码
     * @return 使用确认用例受控文案的问题响应
     */
    private static ResponseEntity<ProblemDetail> confirmationFailure(HttpStatus status, String code) {
        ProblemDetail problem = HttpProblems.create(status, "SSH host key confirmation rejected", "SSH host key confirmation could not be completed.", code);
        return HttpProblems.responseBuilder(problem).build();
    }
}
