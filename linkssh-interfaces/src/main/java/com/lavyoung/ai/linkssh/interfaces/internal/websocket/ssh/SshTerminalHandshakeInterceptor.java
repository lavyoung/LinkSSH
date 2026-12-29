package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshTerminalId;
import com.lavyoung.ai.linkssh.interfaces.CallerSessionValidity;
import com.lavyoung.ai.linkssh.interfaces.HttpProblemDefinition;
import com.lavyoung.ai.linkssh.interfaces.HttpProblems;
import com.lavyoung.ai.linkssh.interfaces.LocalApiHttpProblems;
import com.lavyoung.ai.linkssh.interfaces.internal.protocol.UuidText;
import com.lavyoung.ai.linkssh.interfaces.internal.rest.ssh.SshHttpProblems;
import com.lavyoung.ai.linkssh.interfaces.internal.rest.support.CallerSession;
import com.lavyoung.ai.linkssh.interfaces.internal.rest.support.RequestHttpProblems;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.*;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.server.HandshakeInterceptor;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 在升级前预留终端候选绑定，并在升级失败时撤销本次候选。
 *
 * <p>必须位于既有 API 认证及来源过滤器之后。本组件复用可信 Principal，
 * 不读取令牌、不替代 Origin 校验，不激活绑定或启动传输任务。
 * 组件装配本身不注册网络路由。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
@Component
@Profile("desktop-local")
@RequiredArgsConstructor
public class SshTerminalHandshakeInterceptor implements HandshakeInterceptor {

    /**
     * 相对于应用部署前缀的流路径，供后续路由注册复用。
     */
    static final String PATH = "/api/ssh-terminals/{terminalId}/stream";
    /**
     * 仅用于版本协商，不承载认证信息。
     */
    static final String SUB_PROTOCOL = "linkssh.terminal.v1";
    /**
     * 服务端保存原始候选对象的属性名，供后续 Handler 读取。
     */
    static final String ATTACHMENT_ATTRIBUTE = SshTerminalHandshakeInterceptor.class.getName() + ".attachment";
    /**
     * 复用 Spring 的路径匹配，保留部署前缀支持。
     */
    private static final PathPattern ROUTE = PathPatternParser.defaultInstance.parse(PATH);

    /**
     * 统一处理候选绑定及状态转换。
     */
    @NonNull
    private final SshTerminalStreamService streams;
    /**
     * 服务端提供的可信会话有效性检查。
     */
    @NonNull
    private final CallerSessionValidity sessions;
    /**
     * 升级前继续使用统一 HTTP 问题响应。
     */
    @NonNull
    private final HttpProblems httpProblems;
    /**
     * 失败回调中无法继续传播的撤销故障由此记录脱敏诊断。
     */
    @NonNull
    private final SshTerminalCleanupDiagnostics diagnostics;


    /**
     * 校验可信身份、应用协议和路径，再预留唯一候选绑定。
     *
     * @param request    已经过认证及来源过滤的请求
     * @param response   尚未升级的 HTTP 响应
     * @param handler    后续数据处理器，本方法不调用它
     * @param attributes Spring 将复制到 WebSocket 会话的服务端属性
     * @return 允许继续尝试升级时返回 true，已写出拒绝响应时返回 false
     * @throws IOException           问题响应写出失败
     * @throws IllegalStateException 装配不是 Servlet，或重复使用绑定属性
     * @throws RuntimeException      身份检查、登记或属性发布故障，保留原始原因
     */
    @Override
    public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response, WebSocketHandler handler, Map<String, Object> attributes) throws Exception {
        if (!(request instanceof ServletServerHttpRequest serverHttpRequest)
            || !(response instanceof ServletServerHttpResponse serverHttpResponse)) {
            throw new IllegalStateException("Terminal handshake requires Servlet transport");
        }
        Optional<CallerSession> caller = CallerSession.fromLocalPrincipal(request.getPrincipal());
        if (caller.isEmpty()) {
            return reject(LocalApiHttpProblems.UNAUTHORIZED, serverHttpRequest, serverHttpResponse);
        }

        HttpServletRequest raw = serverHttpRequest.getServletRequest();
        if (request.getMethod() != HttpMethod.GET || request.getURI().getRawQuery() != null
            || request.getURI().getPath().contains(";")) {
            return reject(RequestHttpProblems.INVALID, serverHttpRequest, serverHttpResponse);
        }

        Optional<SshTerminalId> terminalId = target(request, raw.getContextPath());
        if (terminalId.isEmpty()) {
            return reject(RequestHttpProblems.INVALID, serverHttpRequest, serverHttpResponse);
        }

        if (attributes.containsKey(ATTACHMENT_ATTRIBUTE) || raw.getAttribute(ATTACHMENT_ATTRIBUTE) != null) {
            throw new IllegalStateException("Terminal handshake attachment is already present");
        }

        Optional<SshTerminalStream.Attachment> admitted;
        try {
            admitted = streams.beginAttach(caller.orElseThrow().sessionId(), terminalId.orElseThrow(), sessions);
        } catch (SecurityException e) {
            return reject(LocalApiHttpProblems.UNAUTHORIZED, serverHttpRequest, serverHttpResponse);
        }
        if (admitted.isEmpty()) {
            return reject(SshHttpProblems.TERMINAL_NOT_AVAILABLE, serverHttpRequest, serverHttpResponse);
        }

        SshTerminalStream.Attachment attachment = admitted.orElseThrow();
        try {
            attributes.put(ATTACHMENT_ATTRIBUTE, attachment);
            raw.setAttribute(ATTACHMENT_ATTRIBUTE, attachment);
        } catch (RuntimeException | Error failure) {
            try {
                streams.abortAttach(attachment);
            } catch (RuntimeException | Error cleanup) {
                SshTerminalStreamService.preserveFailure(failure, cleanup);
            }
            throw failure;
        }
        return true;
    }

    /**
     * 升级失败时撤销候选；成功升级后由 Handler 接管原始绑定。
     *
     * <p>Spring 拒绝升级可能只设置 HTTP 状态而不抛异常，
     * 因此同时检查异常和 101 状态。撤销不等于关闭 SSH 终端。</p>
     *
     * @param request   原始握手请求，用请求属性关联本次候选
     * @param response  当前升级结果
     * @param handler   后续数据处理器，本方法不调用它
     * @param exception 升级异常，没有异常时为空
     */
    @Override
    public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response, WebSocketHandler handler, @Nullable Exception exception) {
        if (!(request instanceof ServletServerHttpRequest servletRequest)
            || !(response instanceof ServletServerHttpResponse servletResponse)) {
            return;
        }

        HttpServletRequest raw = servletRequest.getServletRequest();
        Object saved = raw.getAttribute(ATTACHMENT_ATTRIBUTE);
        raw.removeAttribute(ATTACHMENT_ATTRIBUTE);
        if (!(saved instanceof SshTerminalStream.Attachment attachment)) {
            return;
        }

        if (exception == null && servletResponse.getServletResponse().getStatus() == HttpStatus.SWITCHING_PROTOCOLS.value()) {
            return;
        }

        try {
            streams.abortAttach(attachment);
        } catch (RuntimeException failure) {
            diagnostics.recordLifecycleFailure(failure);
        }
    }

    /**
     * 只解析应用协议和终端路径，格式错误不读取或回显原始消息。
     *
     * @param request     已认证请求
     * @param contextPath Servlet 容器确认的部署前缀
     * @return 目标终端，协议或路径非法时为空
     */
    private Optional<SshTerminalId> target(ServerHttpRequest request, String contextPath) {
        try {
            List<String> offered = new WebSocketHttpHeaders(request.getHeaders()).getSecWebSocketProtocol();
            if (!offered.equals(List.of(SUB_PROTOCOL))) {
                return Optional.empty();
            }
            PathPattern.PathMatchInfo match = ROUTE.matchAndExtract(RequestPath.parse(request.getURI(), contextPath).pathWithinApplication());
            if (match == null) {
                return Optional.empty();
            }

            return Optional.of(new SshTerminalId(UuidText.parseCanonical(match.getUriVariables().get("terminalId"))));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /**
     * 在升级前按当前请求语言写出统一拒绝响应。
     *
     * @param definition 受控错误定义
     * @param request    Servlet 请求，仅用于语言协商
     * @param response   尚未升级的 Servlet 响应
     * @return 固定返回 false，停止本次升级
     * @throws IOException 响应写出失败
     */
    private boolean reject(HttpProblemDefinition definition, ServletServerHttpRequest request,
                           ServletServerHttpResponse response) throws IOException {
        HttpServletResponse raw = response.getServletResponse();
        if (definition == LocalApiHttpProblems.UNAUTHORIZED) {
            raw.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        }
        httpProblems.write(definition, request.getServletRequest(), raw);
        return false;
    }
}
