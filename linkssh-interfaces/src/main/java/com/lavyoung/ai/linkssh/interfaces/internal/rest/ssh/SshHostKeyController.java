package com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh;

import com.lavyoung.ai.linkssh.execution.SshHostKeyManagement;
import com.lavyoung.ai.linkssh.host.HostId;
import com.lavyoung.ai.linkssh.interfaces.HttpProblems;
import com.lavyoung.ai.linkssh.interfaces.internal.rest.host.HostHttpProblems;
import com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh.request.ConfirmHostKeyRequest;
import com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh.response.HostKeyChallengeResponse;
import com.lavyoung.ai.linkssh.interfaces.internal.rest.support.CallerSession;
import jakarta.validation.Valid;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.MediaType;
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
@Profile("desktop-local")
@RequiredArgsConstructor
public class SshHostKeyController {

    /**
     * 提供服务器身份探测与受控确认的公开应用能力。
     */
    @NonNull
    private final SshHostKeyManagement hostKeyManagement;

    @NonNull
    private final HttpProblems httpProblems;

    @NonNull
    private final SshTimeoutProperties timeouts;

    /**
     * 探测已保存主机的公钥，并返回需要用户确认的信息。
     *
     * <p>目标由后端读取，不接收客户端提供的探测地址或调用者身份。
     * 不提交 SSH 登录凭据，不自动保存信任。</p>
     *
     * @param hostId 已保存的主机配置标识
     * @param caller 统一解析器提供的已认证会话
     * @return 成功返回 200 和待确认信息；不存在返回 404；
     * 配置变化或已有信任返回 409；探测资源繁忙返回 503
     * @throws InterruptedException                等待被中断时恢复标记并传播
     * @throws SshHostKeyManagement.ProbeException 网络或协议探测失败时保留异常链传播
     * @throws RuntimeException                    配置读取等发生未预期故障时继续传播
     */
    @PostMapping("/probe")
    public ResponseEntity<?> probe(@PathVariable("hostId") UUID hostId, CallerSession caller) throws InterruptedException {
        SshHostKeyManagement.ProbeCommand command = new SshHostKeyManagement.ProbeCommand(
            caller.sessionId(), new HostId(hostId), timeouts.probe());
        SshHostKeyManagement.ProbeResult result;
        try {
            result = hostKeyManagement.probe(command);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw e;
        }
        return switch (result) {
            case SshHostKeyManagement.Challenge challenge ->
                ResponseEntity.ok(HostKeyChallengeResponse.from(challenge));

            case SshHostKeyManagement.ProbeRejection rejection -> switch (rejection) {
                case HOST_NOT_FOUND -> httpProblems.response(HostHttpProblems.NOT_FOUND);

                case ENDPOINT_CHANGED -> httpProblems.response(SshHttpProblems.HOST_KEY_ENDPOINT_CHANGED);

                case HOST_ALREADY_TRUSTED -> httpProblems.response(SshHttpProblems.HOST_ALREADY_TRUSTED);

                case CAPACITY_EXCEEDED -> httpProblems.response(SshHttpProblems.HOST_KEY_PROBE_BUSY);
            };
        };
    }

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
            case HOST_NOT_FOUND -> httpProblems.response(HostHttpProblems.NOT_FOUND);
            case INVALID_CONFIRMATION -> httpProblems.response(SshHttpProblems.HOST_KEY_CONFIRMATION_INVALID);
            case ENDPOINT_CHANGED -> httpProblems.response(SshHttpProblems.HOST_KEY_ENDPOINT_CHANGED);
            case HOST_KEY_CONFLICT -> httpProblems.response(SshHttpProblems.HOST_KEY_CONFLICT);
        };
    }

}
