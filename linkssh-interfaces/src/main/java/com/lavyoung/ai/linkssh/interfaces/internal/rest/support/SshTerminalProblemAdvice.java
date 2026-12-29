package com.lavyoung.ai.linkssh.interfaces.internal.rest.support;

import com.lavyoung.ai.linkssh.interfaces.HttpProblems;
import com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh.SshHttpProblems;
import com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh.SshTerminalController;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.io.UncheckedIOException;

/**
 * 将终端入口已知的 I/O 技术故障转换为安全的 HTTP 问题响应。
 *
 * <p>转换前记录完整异常链的脱敏诊断。线程中断保持传播，
 * 不改变资源登记，也不自动重试终端操作。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
@RestControllerAdvice(assignableTypes = SshTerminalController.class)
@Profile("desktop-local")
@RequiredArgsConstructor
public class SshTerminalProblemAdvice {

    /**
     * 提供统一结构、语言协商及响应头。
     */
    @NonNull
    private final HttpProblems httpProblems;
    /**
     * 在丢弃原始异常链前记录一次脱敏诊断。
     */
    @NonNull
    private final DiagnosticRecorder diagnostics;

    /**
     * 返回固定错误定义，并通过 errorId 关联本次诊断。
     *
     * <p>不根据底层异常消息猜测超时或重试安全性。
     * 失败响应不表示资源已经释放。</p>
     *
     * <p>Spring 可以通过 cause 匹配处理器，参数接收原始外层异常，
     * 避免遗漏外层的 suppressed。原始异常是线程中断时恢复标记并继续传播。</p>
     *
     * @param failure 包含完整 cause 和 suppressed 的原始外层异常
     * @return HTTP 500、本地化文案、稳定错误码及诊断关联标识
     * @throws InterruptedException 原始异常为线程中断时保持原样传播
     */
    @ExceptionHandler(UncheckedIOException.class)
    public ResponseEntity<ProblemDetail> ioFailed(Exception failure) throws InterruptedException {
        if (failure instanceof InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw interrupted;
        }
        String errorId = diagnostics.recordAndGenerateErrorId(failure, "ssh.terminal.lifecycle");

        ProblemDetail body = httpProblems.create(SshHttpProblems.TERMINAL_FAILED);
        body.setProperty("errorId", errorId);

        return httpProblems.responseBuilder(body).build();
    }
}
