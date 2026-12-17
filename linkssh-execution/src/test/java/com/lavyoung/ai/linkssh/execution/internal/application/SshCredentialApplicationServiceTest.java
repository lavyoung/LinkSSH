package com.lavyoung.ai.linkssh.execution.internal.application;

import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.CredentialStoreUnavailableException;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.PasswordCredentialMaterial;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshCredentialMaterial;
import com.lavyoung.ai.linkssh.execution.internal.application.port.outbound.SshCredentialStorePort;
import com.lavyoung.ai.linkssh.host.CredentialReference;
import com.lavyoung.ai.linkssh.host.HostId;
import com.lavyoung.ai.linkssh.host.HostManagement;
import com.lavyoung.ai.linkssh.host.SshEndpoint;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** 验证凭据用例的材料所有权、失败传播和补偿删除，不访问系统密钥链。 */
class SshCredentialApplicationServiceTest {

    private final SshCredentialStorePort store = mock(SshCredentialStorePort.class);
    private final HostManagement hosts = mock(HostManagement.class);
    private final SshCredentialApplicationService service = new SshCredentialApplicationService(store, hosts);
    private final HostId hostId = HostId.newId();
    private final SshEndpoint endpoint = new SshEndpoint("host.invalid", 22, "operator");

    @Test
    void shouldSaveExactPasswordWithoutChangingCallerArrayAndCloseInternalMaterial() {
        char[] input = {' ', 'x', '\0', '中', ' '};
        char[] expected = input.clone();
        var captured = new AtomicReference<PasswordCredentialMaterial>();
        doAnswer(invocation -> {
            var material = assertInstanceOf(PasswordCredentialMaterial.class, invocation.getArgument(1));
            captured.set(material);
            char[] copy = material.copyPassword();
            try {
                assertArrayEquals(expected, copy);
            } finally {
                Arrays.fill(copy, '\0');
            }
            return null;
        }).when(store).store(any(), any());

        try {
            CredentialReference result = service.savePassword(input);
            var reference = ArgumentCaptor.forClass(CredentialReference.class);
            verify(store).store(reference.capture(), any());
            assertEquals(reference.getValue(), result);
            assertArrayEquals(expected, input);
            assertThrows(IllegalStateException.class, () -> captured.get().copyPassword());
            verifyNoMoreInteractions(store);
        } finally {
            Arrays.fill(input, '\0');
            Arrays.fill(expected, '\0');
        }
    }

    @Test
    void shouldCloseMaterialAndPreserveStorageFailureWithoutRetrying() {
        var failure = new CredentialStoreUnavailableException(new IllegalStateException("simulated storage failure"));
        var captured = new AtomicReference<PasswordCredentialMaterial>();
        doAnswer(invocation -> {
            captured.set(invocation.getArgument(1));
            throw failure;
        }).when(store).store(any(), any());
        char[] input = {'x'};
        try {
            assertSame(failure, assertThrows(CredentialStoreUnavailableException.class,
                () -> service.savePassword(input)));
            assertEquals('x', input[0]);
            assertThrows(IllegalStateException.class, () -> captured.get().copyPassword());
            verify(store, times(1)).store(any(), any());
            verifyNoMoreInteractions(store);
        } finally {
            Arrays.fill(input, '\0');
        }
    }

    @Test
    void shouldAssignSeparateReferencesEvenForEmptyPasswords() {
        char[] input = new char[0];
        var first = service.savePassword(input);
        var second = service.savePassword(input);
        assertNotEquals(first, second);
        var materials = ArgumentCaptor.forClass(SshCredentialMaterial.class);
        verify(store, times(2)).store(any(), materials.capture());
        materials.getAllValues().forEach(material -> assertThrows(IllegalStateException.class,
            () -> ((PasswordCredentialMaterial) material).copyPassword()));
    }

    @Test
    void shouldRejectNullInputsBeforeAccessingStore() {
        assertThrows(NullPointerException.class, () -> new SshCredentialApplicationService(null, hosts));
        assertThrows(NullPointerException.class, () -> service.savePassword(null));
        assertThrows(NullPointerException.class, () -> service.delete(null));
        assertThrows(NullPointerException.class, () -> new SshCredentialApplicationService(store, null));
        verifyNoInteractions(store, hosts);
    }

    @Test
    void shouldDelegateDeleteAndPreserveIdempotentResult() {
        var reference = new CredentialReference(UUID.randomUUID());
        when(store.delete(reference)).thenReturn(true, false);
        assertTrue(service.delete(reference));
        assertFalse(service.delete(reference));
        verify(store, times(2)).delete(reference);
        verifyNoMoreInteractions(store);
    }

    @Test
    void shouldPreserveDeletionFailureRatherThanReportAbsence() {
        var reference = new CredentialReference(UUID.randomUUID());
        var failure = new CredentialStoreUnavailableException();
        when(store.delete(reference)).thenThrow(failure);
        assertSame(failure, assertThrows(CredentialStoreUnavailableException.class,
            () -> service.delete(reference)));
        verify(store).delete(reference);
        verifyNoMoreInteractions(store);
    }
    @Test
    void shouldAssociateOnlyAfterPasswordMaterialIsClosedAndKeepSavedCredential() {
        var captured = new AtomicReference<PasswordCredentialMaterial>();
        doAnswer(invocation -> { captured.set(invocation.getArgument(1)); return null; })
            .when(store).store(any(), any());
        when(hosts.associateCredential(any())).thenAnswer(invocation -> {
            assertThrows(IllegalStateException.class, () -> captured.get().copyPassword());
            return HostManagement.CredentialAssociationResult.ASSOCIATED;
        });
        char[] input = {'x'};
        try {
            assertEquals(HostManagement.CredentialAssociationResult.ASSOCIATED,
                service.configurePassword(hostId, endpoint, input));
            var reference = ArgumentCaptor.forClass(CredentialReference.class);
            var command = ArgumentCaptor.forClass(HostManagement.AssociateCredentialCommand.class);
            var order = inOrder(store, hosts);
            order.verify(store).store(reference.capture(), any());
            order.verify(hosts).associateCredential(command.capture());
            assertEquals(hostId, command.getValue().hostId());
            assertEquals(endpoint, command.getValue().expectedEndpoint());
            assertEquals(reference.getValue(), command.getValue().credentialReference());
            assertEquals('x', input[0]);
            verifyNoMoreInteractions(store, hosts);
        } finally { Arrays.fill(input, '\0'); }
    }

    @Test
    void shouldDeleteOnlyNewCredentialOnEveryExplicitRejection() {
        for (var rejected : new HostManagement.CredentialAssociationResult[] {
            HostManagement.CredentialAssociationResult.HOST_NOT_FOUND,
            HostManagement.CredentialAssociationResult.ENDPOINT_CHANGED,
            HostManagement.CredentialAssociationResult.CREDENTIAL_ALREADY_CONFIGURED
        }) {
            var isolatedStore = mock(SshCredentialStorePort.class);
            var isolatedHosts = mock(HostManagement.class);
            var isolated = new SshCredentialApplicationService(isolatedStore, isolatedHosts);
            when(isolatedHosts.associateCredential(any())).thenReturn(rejected);
            // 删除返回 false 也代表该引用已不存在，补偿具有幂等语义。
            assertEquals(rejected, isolated.configurePassword(hostId, endpoint, new char[0]));
            var reference = ArgumentCaptor.forClass(CredentialReference.class);
            var order = inOrder(isolatedStore, isolatedHosts);
            order.verify(isolatedStore).store(reference.capture(), any());
            order.verify(isolatedHosts).associateCredential(any());
            order.verify(isolatedStore).delete(reference.getValue());
            verifyNoMoreInteractions(isolatedStore, isolatedHosts);
        }
    }

    @Test
    void shouldKeepCredentialWhenAssociationOutcomeIsUnknownAndPreserveCause() {
        var failure = new IllegalStateException("UNTRUSTED_DETAIL");
        when(hosts.associateCredential(any())).thenThrow(failure);
        assertSame(failure, assertThrows(IllegalStateException.class,
            () -> service.configurePassword(hostId, endpoint, new char[0])));
        verify(store).store(any(), any());
        verify(hosts).associateCredential(any());
        verifyNoMoreInteractions(store, hosts);
    }

    @Test
    void shouldTreatMissingAssociationResultAsUnknownWithoutDeletingCredential() {
        assertThrows(NullPointerException.class,
            () -> service.configurePassword(hostId, endpoint, new char[0]));
        verify(store).store(any(), any());
        verify(hosts).associateCredential(any());
        verifyNoMoreInteractions(store, hosts);
    }

    @Test
    void shouldPreserveCleanupFailureAndBusinessRejection() {
        var failure = new CredentialStoreUnavailableException();
        when(hosts.associateCredential(any())).thenReturn(HostManagement.CredentialAssociationResult.ENDPOINT_CHANGED);
        when(store.delete(any())).thenThrow(failure);
        var propagated = assertThrows(IllegalStateException.class,
            () -> service.configurePassword(hostId, endpoint, new char[0]));
        assertSame(failure, propagated.getCause());
        assertTrue(propagated.getMessage().contains("ENDPOINT_CHANGED"));
        verify(store).store(any(), any());
        verify(hosts).associateCredential(any());
        verify(store).delete(any());
        verifyNoMoreInteractions(store, hosts);
    }

    @Test
    void shouldNotAssociateOrDeleteWhenPasswordStorageFails() {
        var failure = new CredentialStoreUnavailableException();
        doThrow(failure).when(store).store(any(), any());
        assertSame(failure, assertThrows(CredentialStoreUnavailableException.class,
            () -> service.configurePassword(hostId, endpoint, new char[0])));
        verify(store).store(any(), any());
        verifyNoMoreInteractions(store);
        verifyNoInteractions(hosts);
    }

    @Test
    void shouldValidateSetupArgumentsBeforeStoringSecrets() {
        assertThrows(NullPointerException.class, () -> service.configurePassword(null, endpoint, new char[0]));
        assertThrows(NullPointerException.class, () -> service.configurePassword(hostId, null, new char[0]));
        assertThrows(NullPointerException.class, () -> service.configurePassword(hostId, endpoint, null));
        verifyNoInteractions(store, hosts);
    }
}
