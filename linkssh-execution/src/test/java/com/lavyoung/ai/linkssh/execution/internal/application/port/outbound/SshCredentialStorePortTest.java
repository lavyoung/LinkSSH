package com.lavyoung.ai.linkssh.execution.internal.application.port.outbound;

import com.lavyoung.ai.linkssh.host.CredentialReference;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 验证 {@link SshCredentialStorePort} 的最小权限和凭据类型边界。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
class SshCredentialStorePortTest {

    @Test
    void shouldExtendReadOnlyCredentialResolver() {
        assertTrue(SshCredentialResolverPort.class.isAssignableFrom(SshCredentialStorePort.class));
    }

    @Test
    void shouldExposeOnlyStoreAndDeleteManagementOperations() throws NoSuchMethodException {
        Method store = SshCredentialStorePort.class.getMethod(
            "store",
            CredentialReference.class,
            SshCredentialMaterial.class
        );
        Method delete = SshCredentialStorePort.class.getMethod(
            "delete",
            CredentialReference.class
        );
        Set<String> declaredMethodNames = Arrays.stream(SshCredentialStorePort.class.getDeclaredMethods())
            .map(Method::getName)
            .collect(Collectors.toUnmodifiableSet());

        assertEquals(void.class, store.getReturnType());
        assertEquals(boolean.class, delete.getReturnType());
        assertEquals(Set.of("store", "delete"), declaredMethodNames);
    }

    @Test
    void shouldNotExposeRawOrApacheMinaCredentialTypes() {
        boolean exposesForbiddenType = Arrays.stream(SshCredentialStorePort.class.getMethods())
            .flatMap(method -> Stream.concat(
                Arrays.stream(method.getParameterTypes()),
                Stream.of(method.getReturnType())
            ))
            .map(Class::getName)
            .anyMatch(typeName -> typeName.equals(String.class.getName())
                || typeName.equals(char[].class.getName())
                || typeName.equals(byte[].class.getName())
                || typeName.startsWith("org.apache.sshd."));

        assertFalse(exposesForbiddenType);
    }
}
