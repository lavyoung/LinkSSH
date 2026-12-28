package com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh;

import com.lavyoung.ai.linkssh.execution.SshTerminalSize;
import com.lavyoung.ai.linkssh.interfaces.internal.websocket.ssh.SshTerminalServerControl.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamWriteConstraints;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.core.json.JsonWriteFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证服务端控制事件的固定线格式、完整整数精度、共享 Mapper 隔离及并发编码。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
class SshTerminalServerControlCodecTest {

    private static final UUID ID = UUID.fromString("e5884b1c-630e-47bb-9a77-3ab73051f2e3");
    private final JsonMapper base = JsonMapper.builder()
        .enable(SerializationFeature.INDENT_OUTPUT)
        .enable(SerializationFeature.WRAP_ROOT_VALUE)
        .enable(JsonWriteFeature.WRITE_NUMBERS_AS_STRINGS)
        .build();
    private final JsonMapper verifier = JsonMapper.builder().build();
    private final SshTerminalServerControlCodec codec = new SshTerminalServerControlCodec(base);

    @ParameterizedTest
    @MethodSource("vectors")
    void eventsMatchTheSharedWireFormatExactly(SshTerminalServerControl event, String expected) {
        String actual = codec.encode(event);
        assertEquals(expected, actual);
        assertFalse(actual.contains("\n"));
        assertEquals(event instanceof Resized ? 3 : 2, verifier.readTree(actual).size());
        assertDoesNotThrow(() -> SshTerminalControlProtocol.requireMessageText(actual));
    }

    @ParameterizedTest
    @ValueSource(longs = {1, 9007199254740993L, Long.MAX_VALUE})
    void inputSequencesAreStringsAndRemainExact(long sequence) {
        JsonNode root = verifier.readTree(codec.encode(new InputWritten(sequence)));
        assertTrue(root.get("sequence").isString());
        assertEquals(Long.toString(sequence), root.get("sequence").asString());
    }

    @ParameterizedTest
    @ValueSource(longs = {0, 9007199254740993L, Long.MAX_VALUE})
    void outputEndPositionsAreStringsAndRemainExact(long offset) {
        JsonNode root = verifier.readTree(codec.encode(new End(offset)));
        assertTrue(root.get("nextOffset").isString());
        assertEquals(Long.toString(offset), root.get("nextOffset").asString());
    }

    @Test
    void dimensionsRemainIntegersEvenIfTheBaseMapperWritesNumbersAsStrings() {
        JsonNode root = verifier.readTree(codec.encode(new Resized(new SshTerminalSize(120, 32))));
        assertTrue(root.get("columns").isIntegralNumber());
        assertTrue(root.get("rows").isIntegralNumber());
        assertEquals(120, root.get("columns").intValue());
        assertEquals(32, root.get("rows").intValue());
        assertTrue(base.isEnabled(SerializationFeature.INDENT_OUTPUT));
        assertTrue(base.isEnabled(SerializationFeature.WRAP_ROOT_VALUE));
        assertTrue(base.isEnabled(JsonWriteFeature.WRITE_NUMBERS_AS_STRINGS));
    }

    @Test
    void serverEventsCannotBeDecodedAsClientCommands() {
        SshTerminalClientControlCodec inbound = new SshTerminalClientControlCodec(base);
        for (SshTerminalServerControl event : List.of(
            new Ready(ID), new Ping(ID), new Resized(new SshTerminalSize(80, 24)),
            new End(0), new InputWritten(1),
            new Failure(FailureCode.PROTOCOL_VIOLATION, null),
            new Failure(FailureCode.UNEXPECTED_FAILURE, ID))) {
            assertThrows(IllegalArgumentException.class, () -> inbound.decode(codec.encode(event)));
        }
    }

    @Test
    void nullDependenciesAndMessagesFailExplicitly() {
        assertThrows(NullPointerException.class, () -> new SshTerminalServerControlCodec(null));
        assertThrows(NullPointerException.class, () -> codec.encode(null));
    }

    @Test
    void inheritedWriteFailureKeepsItsOriginalCause() {
        JsonMapper restricted = JsonMapper.builder(JsonFactory.builder()
                .streamWriteConstraints(StreamWriteConstraints.builder().maxNestingDepth(0).build()).build())
            .build();
        SshTerminalServerControlCodec bounded = new SshTerminalServerControlCodec(restricted);
        IllegalStateException failure = assertThrows(IllegalStateException.class,
            () -> bounded.encode(new End(0)));
        assertInstanceOf(JacksonException.class, failure.getCause());
        assertEquals("Terminal control serialization failed", failure.getMessage());
    }

    @Test
    void concurrentEncodingDoesNotShareMutableMessageNodes() throws Exception {
        List<Future<String>> pending = new ArrayList<>();
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int index = 0; index < 32; index++) {
                long sequence = index + 1L;
                pending.add(executor.submit(() -> codec.encode(new InputWritten(sequence))));
            }
            for (int index = 0; index < pending.size(); index++) {
                JsonNode root = verifier.readTree(pending.get(index).get(3, TimeUnit.SECONDS));
                assertEquals(2, root.size());
                assertEquals("INPUT_WRITTEN", root.get("type").asString());
                assertEquals(Long.toString(index + 1L), root.get("sequence").asString());
                assertNull(root.get("nonce"));
            }
        }
    }

    @Test
    void protocolViolationOmitsTheMissingIdAndExposesOnlyAllowedFields() {
        String text = codec.encode(new Failure(FailureCode.PROTOCOL_VIOLATION, null));
        assertEquals("{\"type\":\"ERROR\",\"code\":\"TERMINAL.PROTOCOL_VIOLATION\"}", text);
        JsonNode root = verifier.readTree(text);
        assertEquals(Set.of("type", "code"), Set.copyOf(root.propertyNames()));
        assertNull(root.get("errorId"));
        assertFalse(text.contains("null"));
    }

    @Test
    void technicalFailureEmitsOnlyTheStableCodeAndProvidedId() {
        String text = codec.encode(new Failure(FailureCode.UNEXPECTED_FAILURE, ID));
        assertEquals("{\"type\":\"ERROR\",\"code\":\"TERMINAL.UNEXPECTED_FAILURE\",\"errorId\":\"" + ID + "\"}", text);
        JsonNode root = verifier.readTree(text);
        assertEquals(Set.of("type", "code", "errorId"), Set.copyOf(root.propertyNames()));
        assertTrue(root.get("errorId").isString());
        assertEquals(ID.toString(), root.get("errorId").asString());
        assertNull(root.get("message"));
        assertNull(root.get("cause"));
        assertNull(root.get("stackTrace"));
        assertDoesNotThrow(() -> SshTerminalControlProtocol.requireMessageText(text));
    }

    @Test
    void protocolFailureCanCarryAnExistingCorrelationId() {
        JsonNode root = verifier.readTree(codec.encode(new Failure(FailureCode.PROTOCOL_VIOLATION, ID)));
        assertEquals("TERMINAL.PROTOCOL_VIOLATION", root.get("code").asString());
        assertEquals(ID.toString(), root.get("errorId").asString());
        assertEquals(3, root.size());
    }

    @Test
    void concurrentErrorEncodingCannotLeakAnIdIntoAnUncorrelatedMessage() throws Exception {
        List<Future<String>> pending = new ArrayList<>();
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int index = 0; index < 32; index++) {
                boolean technical = index % 2 == 0;
                pending.add(executor.submit(() -> codec.encode(technical
                    ? new Failure(FailureCode.UNEXPECTED_FAILURE, ID)
                    : new Failure(FailureCode.PROTOCOL_VIOLATION, null))));
            }
            for (int index = 0; index < pending.size(); index++) {
                JsonNode root = verifier.readTree(pending.get(index).get(3, TimeUnit.SECONDS));
                assertEquals("ERROR", root.get("type").asString());
                if (index % 2 == 0) {
                    assertEquals(ID.toString(), root.get("errorId").asString());
                    assertEquals(3, root.size());
                } else {
                    assertNull(root.get("errorId"));
                    assertEquals(2, root.size());
                }
            }
        }
    }

    private static Stream<Arguments> vectors() {
        return Stream.of(
            Arguments.of(new Ready(ID), "{\"type\":\"READY\",\"connectionId\":\"" + ID + "\"}"),
            Arguments.of(new InputWritten(3), "{\"type\":\"INPUT_WRITTEN\",\"sequence\":\"3\"}"),
            Arguments.of(new Resized(new SshTerminalSize(120, 32)),
                "{\"type\":\"RESIZED\",\"columns\":120,\"rows\":32}"),
            Arguments.of(new Ping(ID), "{\"type\":\"PING\",\"nonce\":\"" + ID + "\"}"),
            Arguments.of(new End(0), "{\"type\":\"END\",\"nextOffset\":\"0\"}")
        );
    }
}
