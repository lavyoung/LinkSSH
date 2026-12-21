package com.lavyoung.ai.linkssh;

import com.lavyoung.ai.linkssh.host.HostId;
import com.lavyoung.ai.linkssh.host.HostManagement;
import com.lavyoung.ai.linkssh.host.SshEndpoint;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 通过真实 HTTP 和临时 SQLite 验证主机创建及非法请求的拒绝行为。
 *
 * <p>仅使用公开主机用例检查持久化结果，不写入任何凭据正文。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class HostHttpCreateIntegrationTest {

    private static final String FINGERPRINT = "SHA256:AbCdEf0123456789012345678901234567890123456";

    @TempDir
    static Path temporaryDirectory;

    @LocalServerPort
    private int port;

    @Autowired
    private HostManagement hosts;

    private final JsonMapper json = JsonMapper.builder().build();
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    @DynamicPropertySource
    static void configureTestDatabase(DynamicPropertyRegistry registry) {
        registry.add("linkssh.storage.directory", () -> temporaryDirectory.toString());
        registry.add("server.address", () -> "127.0.0.1");
    }

    @BeforeEach
    void clearTestRecords() {
        hosts.findAll().forEach(host -> hosts.delete(host.hostId()));
    }

    @AfterEach
    void closeClient() {
        client.close();
    }

    @Test
    void shouldCreateConfigurationAndExposeItThroughLocationAndList() throws Exception {
        Map<String, Object> request = validRequest();
        var response = post(json.writeValueAsString(request));
        assertThat(response.statusCode()).isEqualTo(201);
        var body = json.readTree(response.body());
        assertThat(body.size()).isEqualTo(1);
        HostId hostId = new HostId(UUID.fromString(body.get("hostId").asString()));
        String location = response.headers().firstValue("Location").orElseThrow();
        assertThat(location).isEqualTo("/api/hosts/" + hostId.value());

        var stored = hosts.findById(hostId).orElseThrow();
        assertThat(stored.displayName()).isEqualTo("测试服务器");
        assertThat(stored.endpoint().hostname()).isEqualTo("server.example.com");
        assertThat(stored.endpoint().username()).isEqualTo("deploy");
        assertThat(stored.endpoint().port()).isEqualTo(2222);
        assertThat(stored.credentialConfigured()).isFalse();
        assertThat(stored.hostKeyTrusted()).isFalse();

        var detail = get(location);
        assertThat(detail.statusCode()).isEqualTo(200);
        assertThat(json.readTree(detail.body()).get("hostId").asString()).isEqualTo(hostId.value().toString());
        assertThat(json.readTree(detail.body()).get("displayName").asString()).isEqualTo("测试服务器");
        assertThat(detail.body()).doesNotContain("password", "privateKey");
        assertThat(json.readTree(get("/api/hosts").body()).size()).isEqualTo(1);
    }

    @ParameterizedTest(name = "reject invalid {0}: {1}")
    @MethodSource("invalidFields")
    void shouldRejectInvalidFieldWithoutChangingExistingData(String field, Object value) throws Exception {
        HostId existingId = seedExistingHost();
        var before = hosts.findById(existingId).orElseThrow();
        var request = validRequest();
        request.put(field, value);

        var response = post(json.writeValueAsString(request));
        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(hosts.findAll()).hasSize(1);
        assertThat(hosts.findById(existingId)).contains(before);
        assertThat(response.body()).doesNotContain(temporaryDirectory.toString(), "stackTrace", "SQLException");
    }

    @ParameterizedTest
    @MethodSource("requiredFields")
    void shouldRejectOmittedFieldWithoutCreatingConfiguration(String field) throws Exception {
        var request = validRequest();
        request.remove(field);
        assertThat(post(json.writeValueAsString(request)).statusCode()).isEqualTo(400);
        assertThat(hosts.findAll()).isEmpty();
    }

    @Test
    void shouldRejectMalformedOrMissingJsonBodyWithoutWriting() throws Exception {
        assertThat(post("{").statusCode()).isEqualTo(400);
        assertThat(post("").statusCode()).isEqualTo(400);
        assertThat(post("null").statusCode()).isEqualTo(400);
        assertThat(hosts.findAll()).isEmpty();
    }

    @Test
    void shouldNotGrantTrustOrAssociateCredentialsFromExtraConfigurationFields() throws Exception {
        var request = validRequest();
        request.put("credentialReference", UUID.randomUUID().toString());
        request.put("expectedHostKeyFingerprint", FINGERPRINT);
        var response = post(json.writeValueAsString(request));
        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(json.readTree(response.body()).get("code").asString()).isEqualTo("REQUEST.BODY_INVALID");
        assertThat(hosts.findAll()).isEmpty();
    }

    @ParameterizedTest(name = "reject strict JSON {0}")
    @MethodSource("invalidJsonContracts")
    void shouldRejectInvalidJsonWithoutChangingExistingData(String description, String input) throws Exception {
        HostId existingId = seedExistingHost();
        var before = hosts.findById(existingId).orElseThrow();
        var response = post(input);
        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(json.readTree(response.body()).get("code").asString()).isEqualTo("REQUEST.BODY_INVALID");
        assertThat(hosts.findAll()).hasSize(1);
        assertThat(hosts.findById(existingId)).contains(before);
    }

    private static Stream<Arguments> invalidJsonContracts() {
        String valid = "{\"displayName\":\"Strict fixture\",\"hostname\":\"example.test\",\"port\":22,\"username\":\"operator\"}";
        return Stream.of(
            Arguments.of("duplicate property", valid.replace("\"port\":22", "\"port\":22,\"port\":23")),
            Arguments.of("unknown property", valid.substring(0, valid.length() - 1) + ",\"unexpected\":1}"),
            Arguments.of("another root value", valid + "{}"),
            Arguments.of("numeric string", valid.replace("\"port\":22", "\"port\":\"22\"")),
            Arguments.of("floating point integer", valid.replace("\"port\":22", "\"port\":22.1"))
        );
    }

    private static Stream<Arguments> invalidFields() {
        return Stream.of(
            Arguments.of("displayName", ""), Arguments.of("displayName", "   "),
            Arguments.of("displayName", "\u2003"), Arguments.of("displayName", null),
            Arguments.of("hostname", "   "), Arguments.of("hostname", null),
            Arguments.of("username", "   "), Arguments.of("username", null),
            Arguments.of("port", 0), Arguments.of("port", -1), Arguments.of("port", 65536),
            Arguments.of("port", null), Arguments.of("port", "invalid-port")
        );
    }

    private static Stream<String> requiredFields() {
        return Stream.of("displayName", "hostname", "port", "username");
    }

    private Map<String, Object> validRequest() {
        var request = new LinkedHashMap<String, Object>();
        request.put("displayName", "  测试服务器  ");
        request.put("hostname", "  server.example.com  ");
        request.put("port", 2222);
        request.put("username", "  deploy  ");
        return request;
    }

    private HostId seedExistingHost() {
        return hosts.create(new HostManagement.CreateCommand("Existing Host", new SshEndpoint("existing.example.com", 22, "deploy")));
    }

    private HttpResponse<String> post(String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/hosts"))
            .timeout(Duration.ofSeconds(5)).header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)).build();
        return client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private HttpResponse<String> get(String path) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
            .timeout(Duration.ofSeconds(5)).GET().build();
        return client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }
}
