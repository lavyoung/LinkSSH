package com.lavyoung.ai.linkssh.session;

import com.lavyoung.ai.linkssh.interfaces.HttpProblems;
import com.lavyoung.ai.linkssh.interfaces.LocalApiHttpProblems;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsUtils;
import org.springframework.web.cors.DefaultCorsProcessor;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.time.Duration;
import java.util.*;

import static com.lavyoung.ai.linkssh.session.LocalApiProtocol.*;

/**
 * 按来源、CORS 和令牌顺序保护本地 API 请求。
 *
 * <p>只用于当前绑定 IPv4 环回地址的本地部署。
 * 认证成功后提供后端会话身份，不读取请求体或记录令牌。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public final class LinkSshLocalApiFilter extends OncePerRequestFilter {

    /**
     * 当前运行会话的令牌校验对象。
     */
    private final LinkSshLocalApiSession session;
    private final HttpProblems httpProblems;

    /**
     * 部署配置允许的完整 Origin，使用精确匹配。
     */
    private final Set<String> allowedOrigins;

    /**
     * 与来源白名单一致的受限跨域配置。
     */
    private final CorsConfiguration corsConfiguration;

    /**
     * 使用 Spring 提供的标准 CORS 请求处理器。
     */
    private final DefaultCorsProcessor corsProcessor = new DefaultCorsProcessor();

    /**
     * 创建本地 API 过滤器。
     *
     * @param session        当前本地会话
     * @param allowedOrigins 允许的完整 Origin 白名单
     * @param httpProblems   统一问题响应门面，不参与认证或来源判定
     * @throws NullPointerException     当依赖或白名单元素为空时抛出
     * @throws IllegalArgumentException 当白名单为空或含无效值时抛出
     */
    public LinkSshLocalApiFilter(LinkSshLocalApiSession session, Set<String> allowedOrigins, HttpProblems httpProblems) {
        this.httpProblems = Objects.requireNonNull(httpProblems, "HTTP problems must not be null");
        this.session = Objects.requireNonNull(session, "Local API session must not be null");
        this.allowedOrigins = Set.copyOf(Objects.requireNonNull(allowedOrigins, "Allowed origins must not be null"));

        if (this.allowedOrigins.isEmpty() || this.allowedOrigins.stream().anyMatch(value -> value.isBlank() || value.contains("*") || value.equals("null"))) {
            throw new IllegalArgumentException("Allowed origins must contain explicit values");
        }

        CorsConfiguration configuration = new CorsConfiguration();
        configuration.setAllowedOrigins(List.copyOf(this.allowedOrigins));
        configuration.setAllowedMethods(List.of("GET", "HEAD", "POST", "PUT", "DELETE", "OPTIONS"));
        configuration.setAllowedHeaders(List.of(HttpHeaders.AUTHORIZATION, HttpHeaders.CONTENT_TYPE, HttpHeaders.ACCEPT, HttpHeaders.ACCEPT_LANGUAGE));
        configuration.setExposedHeaders(List.of(HttpHeaders.LOCATION, HttpHeaders.CONTENT_LANGUAGE));
        configuration.setAllowCredentials(false);
        configuration.setMaxAge(Duration.ofMinutes(5));
        this.corsConfiguration = configuration;
    }

    /**
     * 校验来源、处理 CORS，并为实际请求认证。
     *
     * @param request     当前请求
     * @param response    当前响应
     * @param filterChain 后续过滤器及协议入口
     * @throws ServletException 当后续处理失败时传播
     * @throws IOException      当响应或后续 I/O 失败时传播
     */
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain) throws ServletException, IOException {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");

        if (!hasAllowedSource(request)) {
            httpProblems.write(LocalApiHttpProblems.REQUEST_REJECTED, request, response);
            return;
        }

        if (!corsProcessor.processRequest(corsConfiguration, request, response)) {
            return;
        }
        if (CorsUtils.isPreFlightRequest(request)) {
            return;
        }

        Optional<UUID> authenticated = authenticate(request);
        if (authenticated.isEmpty()) {
            response.setHeader(HttpHeaders.WWW_AUTHENTICATE, AUTHENTICATION_SCHEME);
            httpProblems.write(LocalApiHttpProblems.UNAUTHORIZED, request, response);
            return;
        }

        Principal principal = () -> authenticated.orElseThrow().toString();

        HttpServletRequest identified = new HttpServletRequestWrapper(request) {
            @Override
            public Principal getUserPrincipal() {
                return principal;
            }

            @Override
            public String getRemoteUser() {
                return principal.getName();
            }

            @Override
            public String getAuthType() {
                return AUTHENTICATION_SCHEME;
            }

            @Override
            public boolean isUserInRole(String role) {
                return false;
            }
        };

        filterChain.doFilter(identified, response);
    }

    /**
     * 检查环回来源、实际目标端口和 Origin。
     *
     * @param request 当前请求
     * @return 来源满足约束时为 true
     */
    private boolean hasAllowedSource(HttpServletRequest request) {
        if (!"127.0.0.1".equals(request.getRemoteAddr()) || !"127.0.0.1".equals(request.getLocalAddr())) {
            return false;
        }

        List<String> hosts = Collections.list(request.getHeaders(HttpHeaders.HOST));
        if (hosts.size() != 1) {
            return false;
        }

        String authority = hosts.getFirst();
        int port = request.getLocalPort();
        if (!authority.equals("127.0.0.1:" + port) && !authority.equalsIgnoreCase("localhost:" + port)) {
            return false;
        }

        List<String> origins = Collections.list(request.getHeaders(HttpHeaders.ORIGIN));
        return origins.size() <= 1 && (origins.isEmpty() || allowedOrigins.contains(origins.getFirst()));
    }

    /**
     * 解析令牌并获取后端会话身份。
     *
     * @param request 当前请求
     * @return 认证成功的会话 UUID，否则为空
     */
    private Optional<UUID> authenticate(HttpServletRequest request) {
        List<String> headers = Collections.list(request.getHeaders(HttpHeaders.AUTHORIZATION));
        if (headers.size() != 1) {
            return Optional.empty();
        }

        String header = headers.getFirst();
        if (header.length() != AUTHORIZATION_LENGTH
            || !header.regionMatches(true, 0, AUTHORIZATION_PREFIX, 0, AUTHORIZATION_PREFIX.length())) {
            return Optional.empty();
        }

        byte[] token;
        try {
            token = HexFormat.of().parseHex(header, AUTHORIZATION_PREFIX.length(), header.length());
        } catch (IllegalArgumentException invalidFormat) {
            return Optional.empty();
        }

        try {
            return session.authenticate(token);
        } finally {
            Arrays.fill(token, (byte) 0);
        }
    }

    /**
     * 返回固定安全错误，不回显请求或内部异常。
     *
     * @param response 当前响应
     * @param status   固定状态码
     * @param code     固定错误码
     * @throws IOException 当响应写入失败时抛出
     */
    private static void reject(HttpServletResponse response, int status, String code) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());

        String title = status == 401 ? "Unauthorized" : "Forbidden";
        response.getWriter().write("{\"type\":\"about:blank\",\"title\":\"" + title + "\",\"status\":" + status + ",\"code\":\"" + code + "\"}");
    }
}
