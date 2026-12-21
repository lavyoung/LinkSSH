package com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh;

import com.lavyoung.ai.linkssh.execution.SshCredentialManagement;
import com.lavyoung.ai.linkssh.host.HostId;
import com.lavyoung.ai.linkssh.interfaces.HttpProblems;
import com.lavyoung.ai.linkssh.interfaces.internal.rest.host.HostHttpProblems;
import com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh.request.ConfigurePasswordRequest;
import com.lavyoung.ai.linkssh.interfaces.internal.rest.support.CallerSession;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Arrays;
import java.util.UUID;

/**
 * 将显式保存主机密码的应用用例适配为受保护的本地 HTTP 接口。
 *
 * <p>不验证密码正确性、不建立 SSH 会话，也不授予主机信任。
 * 密码正文只在本次请求中短期存在，响应不返回凭据引用或秘密。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
@RestController
@RequestMapping("/api/hosts/{hostId}/credential")
@Profile("local-windows")
@RequiredArgsConstructor
public class SshCredentialController {

    /**
     * 编排密码保存、主机关联和已知拒绝后的补偿。
     */
    @NonNull
    private final SshCredentialManagement credentials;

    /**
     * 生成稳定错误码与当前请求语言的问题响应。
     */
    @NonNull
    private final HttpProblems httpProblems;

    /**
     * 显式保存用户录入的密码，并关联到对应目标快照的主机。
     *
     * @param caller  已认证的本地会话，先于正文解析，不接受客户端身份字段
     * @param hostId  请求路径中的主机标识
     * @param request 录入时的目标快照及短期密码
     * @return 成功返回 204；主机不存在返回 404；
     * 目标变化或已有凭据返回 409
     * @throws RuntimeException 存储或关联异常保留原因传播，
     *                          不伪报成功或自动重试
     */
    @PostMapping(value = "/password", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> configurePassword(CallerSession caller, @PathVariable("hostId") UUID hostId, @RequestBody ConfigurePasswordRequest request) {
        try (request) {
            char[] password = request.copyPassword();
            try {
                return switch (credentials.configurePassword(new HostId(hostId), request.expectedEndpoint(), password)) {
                    case ASSOCIATED -> ResponseEntity.noContent().build();
                    case HOST_NOT_FOUND -> httpProblems.response(HostHttpProblems.NOT_FOUND);
                    case ENDPOINT_CHANGED -> httpProblems.response(SshHttpProblems.CREDENTIAL_ENDPOINT_CHANGED);
                    case CREDENTIAL_ALREADY_CONFIGURED ->
                        httpProblems.response(SshHttpProblems.CREDENTIAL_ALREADY_CONFIGURED);
                };
            } finally {
                Arrays.fill(password, '\0');
            }
        }
    }
}
