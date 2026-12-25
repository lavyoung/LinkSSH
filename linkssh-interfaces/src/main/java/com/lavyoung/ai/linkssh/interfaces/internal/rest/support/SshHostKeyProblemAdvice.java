package com.lavyoung.ai.linkssh.interfaces.internal.rest.support;

import com.lavyoung.ai.linkssh.execution.SshHostKeyManagement;
import com.lavyoung.ai.linkssh.interfaces.HttpProblemDefinition;
import com.lavyoung.ai.linkssh.interfaces.HttpProblems;
import com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh.SshHostKeyController;
import com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh.SshHttpProblems;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 只处理当前主机探测公开技术异常，转换前记录一次脱敏诊断。
 */
@RestControllerAdvice(assignableTypes = SshHostKeyController.class)
@Profile("desktop-local")
@RequiredArgsConstructor
public class SshHostKeyProblemAdvice {
    private final HttpProblems httpProblems;
    private final DiagnosticRecorder diagnostics;

    /**
     * 保留诊断关联，不返回原始异常及消息。
     *
     * @param failure 应用公开的探测异常及完整原因
     * @return 稳定码、本地化文案和 errorId
     */
    @ExceptionHandler(SshHostKeyManagement.ProbeException.class)
    public ResponseEntity<ProblemDetail> probeFailed(SshHostKeyManagement.ProbeException failure) {
        HttpProblemDefinition definition = switch (failure.failure()) {
            case TIMEOUT -> SshHttpProblems.PROBE_TIMEOUT;
            case UNREACHABLE -> SshHttpProblems.PROBE_UNREACHABLE;
            case UNEXPECTED -> SshHttpProblems.PROBE_FAILED;
        };
        String errorId = diagnostics.recordAndGenerateErrorId(failure, "ssh.host-key.probe");
        ProblemDetail body = httpProblems.create(definition);
        body.setProperty("errorId", errorId);
        return httpProblems.responseBuilder(body).build();
    }
}
