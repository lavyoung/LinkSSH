package com.lavyoung.ai.linkssh.session;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.web.server.WebServer;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 使用与 Rust 相同的公开合成样本验证真实协议读写入口。
 *
 * <p>不使用生产常量生成预期字节，不连接数据库或网络，不读取运行令牌。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
class LocalApiProtocolContractTest {

    @Test
    void shouldReadSharedStartupVectorAndAuthenticateItsHttpHeader() throws Exception {
        JsonNode vector = vectors();
        byte[] startup = HexFormat.of().parseHex(vector.get("startupHex").asString());
        byte[] token = HexFormat.of().parseHex(vector.get("tokenHex").asString());
        Clock clock = Clock.systemUTC();
        try (var session = LinkSshLocalApiSessionInput.read(
            new ByteArrayInputStream(startup), Duration.ofMinutes(5), clock)) {
            assertTrue(session.authenticate(token).isPresent());
            var filter = new LinkSshLocalApiFilter(session, Set.of("http://localhost:1420"), com.lavyoung.ai.linkssh.testsupport.HttpProblemTestSupport.httpProblems());
            String canonical = vector.get("authorization").asString();
            for (String authorization : new String[] {canonical, canonical.toUpperCase(Locale.ROOT)}) {
                var response = new MockHttpServletResponse();
                var called = new AtomicBoolean();
                filter.doFilter(request(authorization), response, (identified, output) -> called.set(true));
                assertTrue(called.get(), "Shared startup/header vectors must identify the same session");
                assertEquals("no-store", response.getHeader("Cache-Control"));
            }
            for (String invalid : new String[] {canonical.substring(0, canonical.length() - 1), canonical + "0"}) {
                var response = new MockHttpServletResponse();
                filter.doFilter(request(invalid), response, (identified, output) -> fail("Invalid header must not proceed"));
                assertEquals(401, response.getStatus());
                assertEquals("Bearer", response.getHeader("WWW-Authenticate"));
            }
        } finally {
            Arrays.fill(startup, (byte) 0);
            Arrays.fill(token, (byte) 0);
        }
    }

    @Test
    void shouldProduceTheSharedReadyVectorsWithActualPublisher() throws Exception {
        for (JsonNode expected : vectors().get("ready")) {
            var owner = mock(ServletWebServerApplicationContext.class);
            var server = mock(WebServer.class);
            when(owner.getEnvironment()).thenReturn(new MockEnvironment().withProperty("server.address", "127.0.0.1"));
            when(owner.getWebServer()).thenReturn(server);
            when(server.getPort()).thenReturn(expected.get("port").asInt());
            var output = new ByteArrayOutputStream();
            var publisher = new LinkSshLocalApiReadySignal(mock(LinkSshLocalApiSession.class), owner, output);
            var event = mock(ApplicationReadyEvent.class);
            when(event.getApplicationContext()).thenReturn(owner);

            publisher.onApplicationEvent(event);

            assertEquals(expected.get("frameHex").asString(), HexFormat.of().formatHex(output.toByteArray()));
        }
    }

    @Test
    void shouldReadTheSharedShutdownVectorWithoutConsumingFollowingData() throws Exception {
        byte[] frame = HexFormat.of().parseHex(vectors().get("shutdownHex").asString());
        byte[] withSentinel = Arrays.copyOf(frame, frame.length + 1);
        withSentinel[frame.length] = 42;
        var input = new ByteArrayInputStream(withSentinel);

        assertEquals(LinkSshLocalApiShutdownInput.Reason.REQUESTED,
            LinkSshLocalApiShutdownInput.awaitShutdown(input));
        assertEquals(42, input.read());
    }

    private static JsonNode vectors() throws Exception {
        try (InputStream input = LocalApiProtocolContractTest.class.getResourceAsStream("/contracts/local-api-protocol-v1.json")) {
            assertNotNull(input, "Shared protocol vectors must be on the test classpath");
            return JsonMapper.builder().build().readTree(input);
        }
    }

    private static MockHttpServletRequest request(String authorization) {
        var request = new MockHttpServletRequest("POST", "/api/hosts");
        request.setRemoteAddr("127.0.0.1");
        request.setLocalAddr("127.0.0.1");
        request.setLocalPort(8081);
        request.addHeader("Host", "127.0.0.1:8081");
        request.addHeader("Authorization", authorization);
        return request;
    }
}
