package com.lavyoung.ai.linkssh;

import com.lavyoung.ai.linkssh.host.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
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
        assertThat(updated.endpoint().hostname()).isEqualTo("updated.example.com");
        assertThat(updated.endpoint().port()).isEqualTo(2200);
        assertThat(updated.endpoint().username()).isEqualTo("updated-user");
        assertThat(updated.credentialConfigured()).isFalse();
        assertThat(updated.hostKeyTrusted()).isFalse();
        assertThat(hosts.findAll()).hasSize(2);
        assertThat(hosts.findById(otherId)).contains(otherBefore);

        var detail = send("GET", hostId.value().toString(), null);
        assertThat(detail.statusCode()).isEqualTo(200);
        assertThat(json.readTree(detail.body()).get("displayName").asString()).isEqualTo("更新服务器");
        assertThat(send("PUT", hostId.value().toString(), json.writeValueAsString(request)).statusCode()).isEqualTo(204);
        assertThat(hosts.findById(hostId)).contains(updated);
    }

    /**
     * 验证真实 HTTP 更新与 SQLite 重新读取共同遵守信任的地址绑定规则。
     */
    @ParameterizedTest
    @CsvSource({"hostname,changed.invalid,false", "port,2201,false",
        "username,another-user,true", "displayName,Renamed Host,true"})
    void shouldInvalidateOnlyAddressBoundTrustAndKeepCredentialReference(
        String field, String value, boolean trustPreserved) throws Exception {
        HostId hostId = createHost();
        var original = hosts.findById(hostId).orElseThrow();
        var reference = new CredentialReference(UUID.randomUUID());
        assertThat(hosts.associateCredential(new HostManagement.AssociateCredentialCommand(
            hostId, original.endpoint(), reference)))
            .isEqualTo(HostManagement.CredentialAssociationResult.ASSOCIATED);
        assertThat(hosts.confirmHostKey(new HostManagement.ConfirmHostKeyCommand(
            hostId, original.endpoint(), "ssh-ed25519", new SshHostKeyFingerprint(FINGERPRINT))))
            .isEqualTo(HostManagement.HostKeyConfirmationResult.CONFIRMED);

        var request = new LinkedHashMap<String, Object>();
        request.put("displayName", original.displayName());
        request.put("hostname", original.endpoint().hostname());
        request.put("port", original.endpoint().port());
        request.put("username", original.endpoint().username());
        request.put(field, field.equals("port") ? Integer.valueOf(value) : value);
        assertThat(send("PUT", hostId.value().toString(), json.writeValueAsString(request)).statusCode())
            .isEqualTo(204);

        var detail = send("GET", hostId.value().toString(), null);
        assertThat(detail.statusCode()).isEqualTo(200);
        var body = json.readTree(detail.body());
        assertThat(body.get("credentialConfigured").asBoolean()).isTrue();
        assertThat(body.get("hostKeyTrusted").asBoolean()).isEqualTo(trustPreserved);
        assertThat(body.has("credentialReference")).isFalse();
        assertThat(body.has("fingerprint")).isFalse();
        if (trustPreserved) {
            var ready = (HostManagement.Ready) hosts.prepareConnection(hostId).orElseThrow();
            assertThat(ready.target().credentialReference()).isEqualTo(reference);
        } else {
            assertThat(hosts.prepareConnection(hostId)).contains(new HostManagement.Pending(false, true));
            assertThat(hosts.confirmHostKey(new HostManagement.ConfirmHostKeyCommand(
                hostId, original.endpoint(), "ssh-ed25519", new SshHostKeyFingerprint(FINGERPRINT))))
                .isEqualTo(HostManagement.HostKeyConfirmationResult.ENDPOINT_CHANGED);
            assertThat(hosts.findById(hostId).orElseThrow().hostKeyTrusted()).isFalse();
        }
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
        return Stream.of(
            Arguments.of("displayName", ""), Arguments.of("displayName", "   "),
            Arguments.of("displayName", "\u2003"), Arguments.of("displayName", null),
            Arguments.of("hostname", "   "), Arguments.of("hostname", null),
            Arguments.of("username", "   "), Arguments.of("username", null),
            Arguments.of("port", 0), Arguments.of("port", -1), Arguments.of("port", 65536),
            Arguments.of("port", null), Arguments.of("port", "invalid-port")
        );
    }

    private HostId createHost() {
        return hosts.create(new HostManagement.CreateCommand("Existing Host", new SshEndpoint("existing.example.com", 22, "deploy")));
    }

    private LinkedHashMap<String, Object> replacement() {
        var request = new LinkedHashMap<String, Object>();
        request.put("displayName", "  更新服务器  ");
        request.put("hostname", "  updated.example.com  ");
        request.put("port", 2200);
        request.put("username", "  updated-user  ");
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
