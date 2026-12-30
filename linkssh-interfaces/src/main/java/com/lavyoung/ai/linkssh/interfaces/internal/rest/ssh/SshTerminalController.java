package com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh;

import com.lavyoung.ai.linkssh.execution.SshSessionId;
import com.lavyoung.ai.linkssh.execution.SshTerminalId;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement;
import com.lavyoung.ai.linkssh.execution.SshTerminalSize;
import com.lavyoung.ai.linkssh.interfaces.HttpProblems;
import com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh.request.OpenTerminalRequest;
import com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh.response.OpenTerminalResponse;
import com.lavyoung.ai.linkssh.interfaces.internal.rest.support.CallerSession;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalStreamService;
import jakarta.validation.Valid;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.net.URI;
import java.util.UUID;
import java.util.concurrent.TimeoutException;

/**
 * 将交互终端的打开、关闭用例适配为 HTTP 接口。
 *
 * <p>通过同一流服务调用 Execution 的公开用例并确认流收尾。
 * 身份来自认证入口，操作预算来自服务端配置。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
@RestController
@RequestMapping("/api/ssh-terminals")
@Profile("desktop-local")
@RequiredArgsConstructor
public class SshTerminalController {

    /**
     * 提供终端生命周期及归属校验的公开应用能力。
     */
    @NonNull
    private final SshTerminalStreamService streams;

    /**
     * 统一构造当前请求语言的问题响应。
     */
    @NonNull
    private final HttpProblems httpProblems;

    /**
     * 服务端配置的 SSH 操作等待预算。
     */
    @NonNull
    private final SshTimeoutProperties timeouts;

    /**
     * 在当前调用者拥有的 SSH 连接上打开 Shell/PTY。
     *
     * @param caller  认证入口提供的可信调用者
     * @param request 父连接标识和初始字符尺寸
     * @return 成功返回 201；父连接不可用返回 404；重复打开返回 409；容量已满返回 503
     * @throws InterruptedException 等待被中断时恢复标记并传播
     * @throws RuntimeException     技术故障保留原始原因向上传播
     */
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> open(CallerSession caller, @Valid @RequestBody OpenTerminalRequest request)
        throws InterruptedException {
        SshTerminalManagement.OpenCommand command = new SshTerminalManagement.OpenCommand(
            caller.sessionId(), new SshSessionId(request.sessionId()),
            new SshTerminalSize(request.columns(), request.rows()), timeouts.terminalOpen());

        SshTerminalManagement.OpenResult result;
        try {
            result = streams.open(command);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw failure;
        }

        return switch (result) {
            case SshTerminalManagement.Opened opened -> {
                URI location = ServletUriComponentsBuilder.fromCurrentRequestUri()
                    .path("/{terminalId}").buildAndExpand(opened.terminalId().value()).toUri();
                yield ResponseEntity.created(location).body(OpenTerminalResponse.from(opened));
            }
            case SshTerminalManagement.OpenRejection rejection -> switch (rejection) {
                case SESSION_NOT_AVAILABLE -> httpProblems.response(SshHttpProblems.SESSION_NOT_AVAILABLE);
                case ALREADY_OPEN -> httpProblems.response(SshHttpProblems.TERMINAL_ALREADY_OPEN);
                case CAPACITY_EXCEEDED -> httpProblems.response(SshHttpProblems.TERMINAL_CAPACITY_EXCEEDED);
            };
        };
    }

    /**
     * 关闭当前调用者拥有的终端，保留父 SSH 连接。
     *
     * @param caller     认证入口提供的可信调用者
     * @param terminalId 待关闭终端的标识
     * @return 完成关闭或幂等无操作后返回 204；清理失败或等待耗尽返回安全问题响应
     * @throws InterruptedException 等待被中断时恢复标记并传播
     * @throws RuntimeException     清理失败时保留原因传播，不伪报成功
     */
    @DeleteMapping("/{terminalId}")
    public ResponseEntity<?> close(CallerSession caller, @PathVariable("terminalId") UUID terminalId)
        throws InterruptedException {
        try {
            SshTerminalStreamService.CloseResult result =
                streams.close(caller.sessionId(), new SshTerminalId(terminalId), timeouts.terminalClose());
            if (result.errorId() != null) {
                ProblemDetail problem = httpProblems.create(SshHttpProblems.TERMINAL_FAILED);
                problem.setProperty("errorId", result.errorId().toString());
                return httpProblems.responseBuilder(problem).build();
            }
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw failure;
        } catch (TimeoutException waiting) {
            return httpProblems.response(SshHttpProblems.TERMINAL_FAILED);
        }
        return ResponseEntity.noContent().build();
    }
}
