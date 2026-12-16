package com.lavyoung.ai.linkssh.localstorage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 在真实文件系统验证受限目录和临时文件权限。
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
class OwnerOnlyFileAccessTest {

    @TempDir
    Path temporaryDirectory;

    @Test
    void shouldCreateAndReopenRestrictedDirectoryAndTemporaryFile() throws IOException {
        Path configured = temporaryDirectory.resolve("parent").resolve("private");
        Path directory = OwnerOnlyFileAccess.createDirectory(configured);
        assertEquals(configured.toRealPath(), directory);
        assertEquals(directory, OwnerOnlyFileAccess.createDirectory(configured));
        OwnerOnlyFileAccess.verifyDirectory(directory);
        Path temporary = OwnerOnlyFileAccess.createTempFile(directory, "fixture-", ".tmp");
        assertEquals(directory, temporary.getParent());
        assertTrue(Files.isRegularFile(temporary));
        if (Files.getFileStore(directory).supportsFileAttributeView("posix")) {
            assertEquals(PosixFilePermissions.fromString("rwx------"), Files.getPosixFilePermissions(directory));
            assertEquals(PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(temporary));
        } else {
            var permissions = Files.getFileAttributeView(temporary, AclFileAttributeView.class);
            var currentUser = directory.getFileSystem().getUserPrincipalLookupService()
                .lookupPrincipalByName(System.getProperty("user.name"));
            var allowed = permissions.getAcl().stream()
                .filter(entry -> entry.type() == AclEntryType.ALLOW).toList();
            assertTrue(!allowed.isEmpty());
            assertTrue(allowed.stream().allMatch(entry -> entry.principal().equals(currentUser)));
        }
    }

    @Test
    void shouldRejectFileInPlaceOfDirectoryAndNullInput() throws IOException {
        Path file = Files.createFile(temporaryDirectory.resolve("file"));
        assertThrows(IOException.class, () -> OwnerOnlyFileAccess.createDirectory(file));
        assertThrows(IOException.class, () -> OwnerOnlyFileAccess.verifyDirectory(file));
        assertThrows(NullPointerException.class, () -> OwnerOnlyFileAccess.createDirectory(null));
        assertThrows(NullPointerException.class, () -> OwnerOnlyFileAccess.verifyDirectory(null));
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    void shouldRejectBroadAclWithoutChangingIt() throws IOException {
        Path directory = OwnerOnlyFileAccess.createDirectory(temporaryDirectory.resolve("private"));
        AclFileAttributeView view = Files.getFileAttributeView(directory, AclFileAttributeView.class);
        var original = view.getAcl();
        var currentUser = directory.getFileSystem().getUserPrincipalLookupService()
            .lookupPrincipalByName(System.getProperty("user.name"));
        var otherPrincipal = Files.getFileAttributeView(temporaryDirectory, AclFileAttributeView.class)
            .getAcl().stream().filter(entry -> entry.type() == AclEntryType.ALLOW)
            .map(AclEntry::principal).filter(principal -> !principal.equals(currentUser)).findFirst();
        assumeTrue(otherPrincipal.isPresent(), "Fixture parent has no other allowed principal");
        var broad = new ArrayList<>(original);
        broad.add(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(otherPrincipal.orElseThrow())
            .setPermissions(AclEntryPermission.READ_DATA).build());
        view.setAcl(broad);
        var effective = view.getAcl();
        try {
            assertThrows(AccessDeniedException.class, () -> OwnerOnlyFileAccess.verifyDirectory(directory));
            assertThrows(AccessDeniedException.class, () -> OwnerOnlyFileAccess.createDirectory(directory));
            assertEquals(effective, view.getAcl());
        } finally {
            view.setAcl(original);
        }
    }

    @Test
    void shouldRejectBroadPosixPermissionsWithoutChangingThem() throws IOException {
        assumeTrue(Files.getFileStore(temporaryDirectory).supportsFileAttributeView("posix"));
        Path directory = OwnerOnlyFileAccess.createDirectory(temporaryDirectory.resolve("private"));
        var broad = PosixFilePermissions.fromString("rwxr-xr-x");
        Files.setPosixFilePermissions(directory, broad);
        try {
            assertThrows(AccessDeniedException.class, () -> OwnerOnlyFileAccess.verifyDirectory(directory));
            assertEquals(broad, Files.getPosixFilePermissions(directory));
        } finally {
            Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------"));
        }
    }

}
