package com.lavyoung.ai.linkssh;

import com.lavyoung.ai.linkssh.host.CredentialReference;
import com.lavyoung.ai.linkssh.host.HostId;
import com.lavyoung.ai.linkssh.host.HostManagement;
import com.lavyoung.ai.linkssh.host.SshHostKeyFingerprint;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 使用真实 HTTP、Spring 装配及临时 SQLite 验证主机查询的协议行为。
 *
 * <p>测试通过公开应用门面准备配置，不访问其他模块 internal，不创建凭据正文
 * 或连接个人服务器。每个用例清理独立测试数据库中的主机记录。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class HostHttpQueryIntegrationTest {

    private static final SshHostKeyFingerprint FINGERPRINT = new SshHostKeyFingerprint(
        "SHA256:AbCdEf0123456789012345678901234567890123456"
    );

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
    void removePreviousTestRecords() {
        hosts.findAll().forEach(host -> hosts.delete(host.hostId()));
    }

    @AfterEach
    void closeClient() {
        client.close();
    }

    @Test
    void shouldReturnJsonEmptyArrayWhenNoHostsExist() throws Exception {
        var response = get("/api/hosts");
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type").orElseThrow()).startsWith("application/json");
        JsonNode body = json.readTree(response.body());
        assertThat(body.isArray()).isTrue();
        assertThat(body.size()).isZero();
    }

    @Test
    void shouldReturnEverySavedHostAsFlatResponse() throws Exception {
        HostId first = createHost("First Host");
        HostId second = createHost("Second Host");
        var response = get("/api/hosts");
        assertThat(response.statusCode()).isEqualTo(200);
        JsonNode body = json.readTree(response.body());
        assertThat(body.isArray()).isTrue();
        assertThat(body.size()).isEqualTo(2);
        Set<String> ids = new HashSet<>();
        for (JsonNode row : body) {
            ids.add(row.get("hostId").asString());
            assertResponse(row, hosts.findById(new HostId(UUID.fromString(row.get("hostId").asString()))).orElseThrow());
        }
        assertThat(ids).containsExactlyInAnyOrder(first.value().toString(), second.value().toString());
    }

    @Test
    void shouldReturnSavedHostDetailsWithoutDomainWrappersOrExtraFields() throws Exception {
        HostId hostId = createHost("测试服务器");
        var response = get("/api/hosts/" + hostId.value());
        assertThat(response.statusCode()).isEqualTo(200);
        assertResponse(json.readTree(response.body()), hosts.findById(hostId).orElseThrow());
    }

    @Test
    void shouldReturn404ForUnknownHost() throws Exception {
        HostId existing = createHost("Existing Host");
        var response = get("/api/hosts/" + UUID.randomUUID());
        assertThat(response.statusCode()).isEqualTo(404);
        assertThat(response.body()).isEmpty();
        assertThat(hosts.findById(existing)).isPresent();
    }

    @Test
    void shouldReturn400ForMalformedHostIdWithoutChangingSavedData() throws Exception {
        HostId hostId = createHost("Existing Host");
        var response = get("/api/hosts/not-a-uuid");
        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(hosts.findAll()).hasSize(1);
        assertThat(hosts.findById(hostId)).isPresent();
        assertThat(response.body()).doesNotContain(temporaryDirectory.toString(), "stackTrace", "SQLException");
    }

    @Test
    void shouldReturn404AfterConfigurationWasDeleted() throws Exception {
        HostId hostId = createHost("Removed Host");
        assertThat(hosts.delete(hostId)).isTrue();
        assertThat(get("/api/hosts/" + hostId.value()).statusCode()).isEqualTo(404);
        assertThat(json.readTree(get("/api/hosts").body()).size()).isZero();
    }

    private HostId createHost(String name) {
        return hosts.create(new HostManagement.CreateCommand(name, "server.example.com", 2222, "deploy",
            new CredentialReference(UUID.randomUUID()), FINGERPRINT));
    }

    private HttpResponse<String> get(String path) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
            .timeout(Duration.ofSeconds(5)).GET().build();
        return client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private void assertResponse(JsonNode body, HostManagement.Details expected) {
        Set<String> fields = new HashSet<>();
        body.propertyNames().forEach(fields::add);
        assertThat(fields).containsExactlyInAnyOrder("hostId", "displayName", "hostname", "port", "username",
            "credentialReference", "expectedHostKeyFingerprint");
        assertThat(body.get("hostId").asString()).isEqualTo(expected.hostId().value().toString());
        assertThat(body.get("displayName").asString()).isEqualTo(expected.displayName());
        assertThat(body.get("hostname").asString()).isEqualTo(expected.hostname());
        assertThat(body.get("port").asInt()).isEqualTo(expected.port());
        assertThat(body.get("username").asString()).isEqualTo(expected.username());
        assertThat(body.get("credentialReference").asString()).isEqualTo(expected.credentialReference().value().toString());
        assertThat(body.get("expectedHostKeyFingerprint").asString()).isEqualTo(expected.expectedHostKeyFingerprint().value());
    }
}
