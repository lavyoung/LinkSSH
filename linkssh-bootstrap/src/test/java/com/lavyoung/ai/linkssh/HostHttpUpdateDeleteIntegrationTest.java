package com.lavyoung.ai.linkssh;

import com.lavyoung.ai.linkssh.host.CredentialReference;
import com.lavyoung.ai.linkssh.host.HostId;
import com.lavyoung.ai.linkssh.host.HostManagement;
import com.lavyoung.ai.linkssh.host.SshHostKeyFingerprint;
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
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 用真实 HTTP 和临时 SQLite 验证配置完整更新、删除及失败时的数据保留。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class HostHttpUpdateDeleteIntegrationTest {

    private static final String FINGERPRINT = "SHA256:AbCdEf0123456789012345678901234567890123456";
    private static final String UPDATED_FINGERPRINT = "SHA256:ZbCdEf0123456789012345678901234567890123456";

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
    void shouldReplaceEveryConfigurationFieldAndPreserveIdentity() throws Exception {
        HostId hostId = createHost();
        HostId otherId = createHost();
        var otherBefore = hosts.findById(otherId).orElseThrow();
        var request = replacement();
        var response = send("PUT", hostId.value().toString(), json.writeValueAsString(request));

        assertThat(response.statusCode()).isEqualTo(204);
        assertThat(response.body()).isEmpty();
        var updated = hosts.findById(hostId).orElseThrow();
        assertThat(updated.hostId()).isEqualTo(hostId);
        assertThat(updated.displayName()).isEqualTo("更新服务器");
        assertThat(updated.hostname()).isEqualTo("updated.example.com");
        assertThat(updated.port()).isEqualTo(2200);
        assertThat(updated.username()).isEqualTo("updated-user");
        assertThat(updated.credentialReference().value().toString()).isEqualTo(request.get("credentialReference"));
        assertThat(updated.expectedHostKeyFingerprint().value()).isEqualTo(UPDATED_FINGERPRINT);
        assertThat(hosts.findAll()).hasSize(2);
        assertThat(hosts.findById(otherId)).contains(otherBefore);

        var detail = send("GET", hostId.value().toString(), null);
        assertThat(detail.statusCode()).isEqualTo(200);
        assertThat(json.readTree(detail.body()).get("displayName").asString()).isEqualTo("更新服务器");
        assertThat(send("PUT", hostId.value().toString(), json.writeValueAsString(request)).statusCode()).isEqualTo(204);
        assertThat(hosts.findById(hostId)).contains(updated);
    }

    @Test
    void shouldNotInsertConfigurationWhenUpdatingUnknownHost() throws Exception {
        HostId existing = createHost();
        var before = hosts.findById(existing).orElseThrow();
        var response = send("PUT", UUID.randomUUID().toString(), json.writeValueAsString(replacement()));
        assertThat(response.statusCode()).isEqualTo(404);
        assertThat(hosts.findAll()).hasSize(1);
        assertThat(hosts.findById(existing)).contains(before);
    }

    @ParameterizedTest
    @MethodSource("invalidFields")
    void shouldRejectInvalidUpdateAndKeepOriginalConfiguration(String field, Object value) throws Exception {
        HostId hostId = createHost();
        var before = hosts.findById(hostId).orElseThrow();
        var request = replacement();
        request.put(field, value);
        assertThat(send("PUT", hostId.value().toString(), json.writeValueAsString(request)).statusCode()).isEqualTo(400);
        assertThat(hosts.findById(hostId)).contains(before);
        assertThat(hosts.findAll()).hasSize(1);
    }

    @Test
    void shouldRejectIncompleteOrMalformedUpdateWithoutChangingConfiguration() throws Exception {
        HostId hostId = createHost();
        var before = hosts.findById(hostId).orElseThrow();
        var request = replacement();
        request.remove("port");
        for (String body : new String[] {json.writeValueAsString(request), "{", "", "null"}) {
            assertThat(send("PUT", hostId.value().toString(), body).statusCode()).isEqualTo(400);
            assertThat(hosts.findById(hostId)).contains(before);
        }
    }

    @Test
    void shouldRejectMalformedPathForBothWriteOperations() throws Exception {
        HostId hostId = createHost();
        var before = hosts.findById(hostId).orElseThrow();
        assertThat(send("PUT", "not-a-uuid", json.writeValueAsString(replacement())).statusCode()).isEqualTo(400);
        assertThat(send("DELETE", "not-a-uuid", null).statusCode()).isEqualTo(400);
        assertThat(hosts.findById(hostId)).contains(before);
        assertThat(hosts.findAll()).hasSize(1);
    }

    @Test
    void shouldDeleteOnlySelectedConfigurationAndReport404OnRepeatedDelete() throws Exception {
        HostId selected = createHost();
        HostId other = createHost();
        var before = hosts.findById(other).orElseThrow();
        var response = send("DELETE", selected.value().toString(), null);
        assertThat(response.statusCode()).isEqualTo(204);
        assertThat(response.body()).isEmpty();
        assertThat(send("GET", selected.value().toString(), null).statusCode()).isEqualTo(404);
        assertThat(send("DELETE", selected.value().toString(), null).statusCode()).isEqualTo(404);
        assertThat(hosts.findAll()).hasSize(1);
        assertThat(hosts.findById(other)).contains(before);
    }

    @Test
    void shouldReturn404ForUnknownDeleteWithoutChangingConfiguration() throws Exception {
        HostId hostId = createHost();
        var before = hosts.findById(hostId).orElseThrow();
        assertThat(send("DELETE", UUID.randomUUID().toString(), null).statusCode()).isEqualTo(404);
        assertThat(hosts.findAll()).hasSize(1);
        assertThat(hosts.findById(hostId)).contains(before);
    }

    private static Stream<Arguments> invalidFields() {
        return Stream.of(Arguments.of("displayName", "   "), Arguments.of("hostname", null),
            Arguments.of("port", 0), Arguments.of("port", 65536), Arguments.of("username", ""),
            Arguments.of("credentialReference", "not-a-uuid"),
            Arguments.of("expectedHostKeyFingerprint", "invalid-fingerprint"));
    }

    private HostId createHost() {
        return hosts.create(new HostManagement.CreateCommand("Existing Host", "existing.example.com", 22,
            "deploy", new CredentialReference(UUID.randomUUID()), new SshHostKeyFingerprint(FINGERPRINT)));
    }

    private LinkedHashMap<String, Object> replacement() {
        var request = new LinkedHashMap<String, Object>();
        request.put("displayName", "  更新服务器  ");
        request.put("hostname", "  updated.example.com  ");
        request.put("port", 2200);
        request.put("username", "  updated-user  ");
        request.put("credentialReference", UUID.randomUUID().toString());
        request.put("expectedHostKeyFingerprint", UPDATED_FINGERPRINT);
        return request;
    }

    private HttpResponse<String> send(String method, String hostId, String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/hosts/" + hostId))
            .timeout(Duration.ofSeconds(5));
        if (body != null) {
            request.header("Content-Type", "application/json");
        }
        request.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
            : HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }
}
