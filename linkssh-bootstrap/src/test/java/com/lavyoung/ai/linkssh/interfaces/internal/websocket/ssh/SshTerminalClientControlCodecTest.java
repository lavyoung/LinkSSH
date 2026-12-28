package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshTerminalSize;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalClientControl.OutputAck;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalClientControl.Pong;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalClientControl.Resize;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证真实 Jackson 解码、严格字段与数值边界、Mapper 复用及并发隔离。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
class SshTerminalClientControlCodecTest {

    private static final String ACK = "{\"type\":\"OUTPUT_ACK\",\"nextOffset\":\"3\"}";
    private static final UUID NONCE = UUID.fromString("e5884b1c-630e-47bb-9a77-3ab73051f2e3");
    private final JsonMapper base = JsonMapper.builder()
        .disable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
        .disable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .build();
    private final SshTerminalClientControlCodec codec = new SshTerminalClientControlCodec(base);

    @Test
    void sharedExamplesProduceTheExistingTypedMessages() {
        assertEquals(new OutputAck(3), codec.decode(ACK));
        assertEquals(new Resize(new SshTerminalSize(120, 32)),
            codec.decode("{\"type\":\"RESIZE\",\"columns\":120,\"rows\":32}"));
        assertEquals(new Pong(NONCE), codec.decode("{\"type\":\"PONG\",\"nonce\":\"" + NONCE + "\"}"));
        assertEquals(new Resize(new SshTerminalSize(1, SshTerminalSize.MAX_ROWS)),
            codec.decode("{\"rows\":1000,\"columns\":1,\"type\":\"RESIZE\"}"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "9007199254740993", "9223372036854775807"})
    void offsetPreservesTheFullLongRange(String value) {
        OutputAck result = assertInstanceOf(OutputAck.class,
            codec.decode("{\"nextOffset\":\"" + value + "\",\"type\":\"OUTPUT_ACK\"}"));
        assertEquals(Long.parseLong(value), result.nextOffset());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "", "-1", "+1", "01", "00", " 1", "1 ", "1.0", "1e2",
        "9223372036854775808", "99999999999999999999", "１２", "١"
    })
    void invalidOffsetSyntaxAndOverflowAreRejected(String value) {
        assertThrows(IllegalArgumentException.class,
            () -> codec.decode("{\"type\":\"OUTPUT_ACK\",\"nextOffset\":\"" + value + "\"}"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "", " ", "null", "[]", "true", "1", "\"OUTPUT_ACK\"", "{}",
        "{\"type\":null}", "{\"type\":1}", "{\"type\":[]}",
        "{\"type\":\"OUTPUT_ACK\"}", "{\"type\":\"OUTPUT_ACK\",\"nextOffset\":0}",
        "{\"type\":\"OUTPUT_ACK\",\"nextOffset\":null}",
        "{\"type\":\"OUTPUT_ACK\",\"nextOffset\":[]}",
        "{\"type\":\"OUTPUT_ACK\",\"nextOffset\":\"0\",\"callerSessionId\":\"forged\"}",
        "{\"type\":\"OUTPUT_ACK\",\"nextOffset\":\"0\",\"version\":1}",
        "{\"type\":\"RESIZE\",\"columns\":\"120\",\"rows\":32}",
        "{\"type\":\"RESIZE\",\"columns\":1.5,\"rows\":32}",
        "{\"type\":\"RESIZE\",\"columns\":1e2,\"rows\":32}",
        "{\"type\":\"RESIZE\",\"columns\":2147483648,\"rows\":32}",
        "{\"type\":\"RESIZE\",\"columns\":0,\"rows\":32}",
        "{\"type\":\"RESIZE\",\"columns\":120,\"rows\":1001}",
        "{\"type\":\"RESIZE\",\"columns\":120}",
        "{\"type\":\"PONG\",\"nonce\":3}",
        "{\"type\":\"PONG\",\"nonce\":\"1-1-1-1-1\"}"
    })
    void malformedStructureMissingFieldsAndCoercionAreRejected(String text) {
        assertThrows(IllegalArgumentException.class, () -> codec.decode(text));
    }

    @ParameterizedTest
    @ValueSource(strings = {"READY", "INPUT_WRITTEN", "RESIZED", "PING", "END", "ERROR", "UNKNOWN"})
    void inboundMessagesCannotUseTheServerDirection(String type) {
        assertThrows(IllegalArgumentException.class, () -> codec.decode("{\"type\":\"" + type + "\"}"));
    }

    @Test
    void pongRequiresLowercaseCanonicalTextEvenThoughTheSharedParserAcceptsCase() {
        assertThrows(IllegalArgumentException.class, () -> codec.decode(
            "{\"type\":\"PONG\",\"nonce\":\"" + NONCE.toString().toUpperCase(Locale.ROOT) + "\"}"));
    }

    @Test
    void codecEnforcesDuplicatesAndTrailingTokensWithoutChangingTheBaseMapper() {
        assertThrows(IllegalArgumentException.class,
            () -> codec.decode("{\"type\":\"OUTPUT_ACK\",\"nextOffset\":\"0\",\"nextOffset\":\"1\"}"));
        assertThrows(IllegalArgumentException.class,
            () -> codec.decode("{\"type\":\"OUTPUT_ACK\",\"type\":\"PONG\",\"nextOffset\":\"0\"}"));
        assertThrows(IllegalArgumentException.class, () -> codec.decode(ACK + " {}"));
        assertThrows(IllegalArgumentException.class, () -> codec.decode(ACK + " true"));
        assertFalse(base.isEnabled(StreamReadFeature.STRICT_DUPLICATE_DETECTION));
        assertFalse(base.isEnabled(DeserializationFeature.FAIL_ON_TRAILING_TOKENS));
        assertEquals("1", base.readTree("{\"x\":\"0\",\"x\":\"1\"}").get("x").asString());
        assertTrue(base.readTree(ACK + " {}").isObject());
    }

    @Test
    void inheritedFactoryConstraintsArePreservedByTheReader() {
        JsonMapper restricted = JsonMapper.builder(JsonFactory.builder()
                .streamReadConstraints(StreamReadConstraints.builder().maxStringLength(10).build()).build())
            .build();
        SshTerminalClientControlCodec bounded = new SshTerminalClientControlCodec(restricted);
        assertEquals(new OutputAck(3), bounded.decode(ACK));
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
            () -> bounded.decode("{\"type\":\"PONG\",\"nonce\":\"" + NONCE + "\"}"));
        assertInstanceOf(JacksonException.class, failure.getCause());
        assertEquals(10, restricted.tokenStreamFactory().streamReadConstraints().getMaxStringLength());
    }

    @Test
    void utf8ByteLimitAcceptsTheExactLimitAndRejectsLargerOrMalformedText() {
        // 固定 v1 线格式边界，避免生产常量误改时测试跟着接受新上限。
        int limit = 4 * 1024;
        assertEquals(new OutputAck(3), codec.decode(ACK + " ".repeat(limit - ACK.length())));
        assertThrows(IllegalArgumentException.class, () -> codec.decode(ACK + " ".repeat(limit)));
        String multibyte = "{\"type\":\"OUTPUT_ACK\",\"nextOffset\":\"0\",\"x\":\"" + "中".repeat(1400) + "\"}";
        assertTrue(multibyte.length() < limit);
        assertTrue(assertThrows(IllegalArgumentException.class,
            () -> codec.decode(multibyte)).getMessage().contains("byte limit"));
        assertThrows(IllegalArgumentException.class, () -> codec.decode(ACK + (char) 0xd800));
        assertThrows(NullPointerException.class, () -> codec.decode(null));
        assertThrows(NullPointerException.class, () -> new SshTerminalClientControlCodec(null));
    }

    @Test
    void parseFailureKeepsItsCauseButTheTopLevelMessageDoesNotEchoThePayload() {
        String marker = "synthetic-sensitive-marker";
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
            () -> codec.decode("{\"type\":\"OUTPUT_ACK\",\"nextOffset\":\"" + marker));
        assertNotNull(failure.getCause());
        assertFalse(failure.getMessage().contains(marker));
    }

    @Test
    void theSameReaderCanDecodeConcurrentMessagesWithoutSharingRequestState() throws Exception {
        List<Future<SshTerminalClientControl>> pending = new ArrayList<>();
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int index = 0; index < 32; index++) {
                long offset = index;
                pending.add(executor.submit(() -> codec.decode(
                    "{\"type\":\"OUTPUT_ACK\",\"nextOffset\":\"" + offset + "\"}")));
            }
            for (int index = 0; index < pending.size(); index++) {
                assertEquals(new OutputAck(index), pending.get(index).get(3, TimeUnit.SECONDS));
            }
        }
    }
}
