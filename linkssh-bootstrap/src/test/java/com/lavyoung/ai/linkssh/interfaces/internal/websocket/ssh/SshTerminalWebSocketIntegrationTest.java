package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshSessionId;
import com.lavyoung.ai.linkssh.execution.SshTerminalData;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement.OpenCommand;
import com.lavyoung.ai.linkssh.execution.SshTerminalManagement.Opened;
import com.lavyoung.ai.linkssh.execution.SshTerminalSize;
import com.lavyoung.ai.linkssh.execution.internal.infrastructure.ssh.MinaTerminalLoopback;
import com.lavyoung.ai.linkssh.interfaces.HttpProblems;
import com.lavyoung.ai.linkssh.interfaces.internal.rest.support.CallerSession;
import com.lavyoung.ai.linkssh.session.LinkSshLocalApiFilter;
import com.lavyoung.ai.linkssh.session.LinkSshLocalApiSession;
import com.lavyoung.ai.linkssh.session.LinkSshLocalApiSessionInput;
import com.lavyoung.ai.linkssh.testsupport.HttpProblemTestSupport;
import jakarta.servlet.http.HttpServletRequest;
import org.apache.catalina.startup.Tomcat;
import org.apache.tomcat.util.descriptor.web.FilterDef;
import org.apache.tomcat.util.descriptor.web.FilterMap;
import org.apache.tomcat.websocket.server.WsSci;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 实际 Tomcat WebSocket → 新流服务 → 生产 MINA 终端通道 → 真实 SSH 回环。
 * 使用实际本地认证过滤器、临时公钥及固定主机公钥；Shell 仅回显合成字节。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
@Timeout(30)
class SshTerminalWebSocketIntegrationTest {
    @TempDir
    Path base;

    @Test
    void authenticatedRealWebSocketTransfersMinaBytesAcknowledgementResizeAndClose() throws Exception {
        // 公开合成启动帧；不读取用户 Token、密码或私钥。
        byte[] startup = HexFormat.of().parseHex("4c53415301" + "35".repeat(32));
        try (LinkSshLocalApiSession identity = LinkSshLocalApiSessionInput.read(
            new ByteArrayInputStream(startup), Duration.ofMinutes(5), Clock.systemUTC())) {
            authenticatedLoop(identity);
        } finally {
            Arrays.fill(startup, (byte) 0);
        }
    }

    private void authenticatedLoop(LinkSshLocalApiSession identity) throws Exception {
        HttpProblems problems = HttpProblemTestSupport.httpProblems();
        LinkSshLocalApiFilter filter = new LinkSshLocalApiFilter(identity, Set.of("http://localhost:1420"), problems);
        MockHttpServletRequest probe = new MockHttpServletRequest("GET", "/api/ssh-terminals");
        probe.setServerName("127.0.0.1");
        probe.setServerPort(49161);
        probe.setLocalPort(49161);
        probe.setRemoteAddr("127.0.0.1");
        probe.setLocalAddr("127.0.0.1");
        probe.addHeader("Host", "127.0.0.1:49161");
        probe.addHeader("Authorization", "Bearer " + "35".repeat(32));
        AtomicReference<UUID> authenticated = new AtomicReference<>();
        filter.doFilter(probe, new MockHttpServletResponse(), (request, response) ->
            authenticated.set(CallerSession.fromLocalPrincipal(((HttpServletRequest) request).getUserPrincipal()).orElseThrow().sessionId()));
        UUID caller = Objects.requireNonNull(authenticated.get());
        Tomcat tomcat = new Tomcat();
        tomcat.setBaseDir(base.resolve("tomcat").toString());
        tomcat.setHostname("127.0.0.1");
        tomcat.setPort(0);
        tomcat.getConnector().setProperty("address", "127.0.0.1");
        org.apache.catalina.Context servlet = tomcat.addContext("", base.toString());
        servlet.addServletContainerInitializer(new WsSci(), Set.of());
        try (MinaTerminalLoopback ssh = new MinaTerminalLoopback(caller)) {
            AnnotationConfigWebApplicationContext context = new AnnotationConfigWebApplicationContext();
            context.getEnvironment().setActiveProfiles("desktop-local");
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("reference", Map.of(
                "linkssh.ssh.terminal.max-terminals", "2",
                "linkssh.local-api.allowed-origins", "http://localhost:1420")));
            context.addBeanFactoryPostProcessor(factory -> {
                factory.setConversionService(ApplicationConversionService.getSharedInstance());
                factory.registerSingleton("referenceTerminals", ssh);
                factory.registerSingleton("referenceSessions", identity);
                factory.registerSingleton("referenceProblems", problems);
                factory.registerSingleton("referenceJson", JsonMapper.builder().build());
            });
            context.register(WebConfiguration.class, SshTerminalStreamConfiguration.class,
                SshTerminalTaskConfiguration.class, SshTerminalProtocolConfiguration.class,
                SshTerminalWebSocketConfiguration.class, SshTerminalWebSocketHandler.class,
                SshTerminalHandshakeInterceptor.class, SshTerminalCleanupDiagnostics.class);
            DispatcherServlet dispatcher = new DispatcherServlet(context);
            org.apache.catalina.Wrapper wrapper = Tomcat.addServlet(servlet, "reference-dispatcher", dispatcher);
            wrapper.setLoadOnStartup(1);
            servlet.addServletMappingDecoded("/", "reference-dispatcher");
            FilterDef definition = new FilterDef();
            definition.setFilterName("reference-principal");
            definition.setFilter(filter);
            servlet.addFilterDef(definition);
            FilterMap mapping = new FilterMap();
            mapping.setFilterName("reference-principal");
            mapping.addURLPattern("/api/*");
            servlet.addFilterMap(mapping);
            try {
                tomcat.start();
                SshTerminalStreamService streams = context.getBean(SshTerminalStreamService.class);
                SshTerminalStreamRegistry registry = context.getBean(SshTerminalStreamRegistry.class);
                Opened opened = assertInstanceOf(Opened.class, streams.open(new OpenCommand(caller,
                    SshSessionId.newId(), new SshTerminalSize(80, 24), Duration.ofSeconds(3))));
                int port = tomcat.getConnector().getLocalPort();
                BlockingQueue<String> text = new LinkedBlockingQueue<>();
                BlockingQueue<byte[]> bytes = new LinkedBlockingQueue<>();
                try (HttpClient client = HttpClient.newHttpClient()) {
                    URI address = URI.create("ws://127.0.0.1:" + port + "/api/ssh-terminals/" + opened.terminalId().value() + "/stream");
                    ExecutionException unauthenticated = assertThrows(ExecutionException.class, () ->
                        client.newWebSocketBuilder().subprotocols("linkssh.terminal.v1")
                            .buildAsync(address, new WebSocket.Listener() {
                            }).get(3, TimeUnit.SECONDS));
                    assertEquals(401, ((WebSocketHandshakeException) unauthenticated.getCause()).getResponse().statusCode());
                    ExecutionException untrusted = assertThrows(ExecutionException.class, () ->
                        client.newWebSocketBuilder().subprotocols("linkssh.terminal.v1")
                            .header("Authorization", "Bearer " + "35".repeat(32)).header("Origin", "https://untrusted.invalid")
                            .buildAsync(address, new WebSocket.Listener() {
                            }).get(3, TimeUnit.SECONDS));
                    assertEquals(403, ((WebSocketHandshakeException) untrusted.getCause()).getResponse().statusCode());
                    assertEquals(1, registry.size());
                    WebSocket socket = client.newWebSocketBuilder().subprotocols("linkssh.terminal.v1")
                        .header("Authorization", "Bearer " + "35".repeat(32)).header("Origin", "http://localhost:1420")
                        .buildAsync(URI.create("ws://127.0.0.1:" + port + "/api/ssh-terminals/" + opened.terminalId().value() + "/stream"),
                            new WebSocket.Listener() {
                                @Override
                                public void onOpen(WebSocket socket) {
                                    socket.request(1);
                                }

                                @Override
                                public CompletionStage<?> onText(WebSocket socket, CharSequence value, boolean last) {
                                    assertTrue(last);
                                    text.add(value.toString());
                                    socket.request(1);
                                    return null;
                                }

                                @Override
                                public CompletionStage<?> onBinary(WebSocket socket, ByteBuffer value, boolean last) {
                                    assertTrue(last);
                                    byte[] copy = new byte[value.remaining()];
                                    value.get(copy);
                                    bytes.add(copy);
                                    socket.request(1);
                                    return null;
                                }
                            }).get(5, TimeUnit.SECONDS);
                    assertTrue(nextText(text, "READY").contains("\"connectionId\""));
                    byte[] input = "pwd\n".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    try (SshTerminalData data = SshTerminalData.copyOf(input, 0, input.length)) {
                        socket.sendBinary(ByteBuffer.wrap(SshTerminalBinaryCodec.encode(
                            SshTerminalBinaryCodec.Kind.INPUT, 1, data)), true).get(3, TimeUnit.SECONDS);
                    }
                    assertTrue(nextText(text, "INPUT_WRITTEN").contains("\"sequence\":\"1\""));
                    byte[] message = bytes.poll(3, TimeUnit.SECONDS);
                    assertNotNull(message);
                    long nextOffset;
                    try (SshTerminalBinaryCodec.Frame frame = SshTerminalBinaryCodec.decode(ByteBuffer.wrap(message),
                        SshTerminalBinaryCodec.Kind.OUTPUT)) {
                        byte[] actual = new byte[frame.data().size()];
                        frame.data().copyTo(actual, 0);
                        assertArrayEquals(input, actual);
                        nextOffset = frame.position() + actual.length;
                    }
                    socket.sendText("{\"type\":\"OUTPUT_ACK\",\"nextOffset\":\"" + nextOffset + "\"}", true).get(3, TimeUnit.SECONDS);
                    socket.sendText("{\"type\":\"RESIZE\",\"columns\":120,\"rows\":40}", true).get(3, TimeUnit.SECONDS);
                    nextText(text, "RESIZED");
                    assertTrue(ssh.resized());
                    socket.sendClose(WebSocket.NORMAL_CLOSURE, "done").get(3, TimeUnit.SECONDS);
                    org.awaitility.Awaitility.await().atMost(5, TimeUnit.SECONDS).until(() -> registry.size() == 0);
                }

            } finally {
                tomcat.stop();
                tomcat.destroy();
                context.close();
            }
        }
    }

    private static String nextText(BlockingQueue<String> queue, String type) throws Exception {
        long started = System.nanoTime();
        while (System.nanoTime() - started < TimeUnit.SECONDS.toNanos(5)) {
            String value = queue.poll(100, TimeUnit.MILLISECONDS);
            if (value != null && value.contains("\"type\":\"" + type + "\"")) return value;
        }
        throw new AssertionError("Missing " + type);
    }

    /**
     * 仅用于隔离真实网络检查的 Spring MVC 配置。
     *
     * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
     * @version 0.1.0
     */
    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    static class WebConfiguration {
    }
}
