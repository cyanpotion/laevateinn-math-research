package com.xenoamess.cyan_potion.laevateinn.identity;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.EnumSet;
import java.util.List;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.WRITE;

/** All paths are fixed. No alias, paper title or personal data enters a file name. */
final class PrivateFile {
    private static final Object WRITER = new Object();
    private static final int MAX_BYTES = 16 * 1024 * 1024;
    private final Path directory;
    private final Path file;

    PrivateFile(Path profile) {
        directory = profile.toAbsolutePath().normalize().resolve("identity");
        file = directory.resolve("book.json");
    }

    byte[] read() throws IOException {
        if (Files.notExists(directory, NOFOLLOW_LINKS)) {
            return null;
        }
        checkDirectory();
        if (Files.notExists(file, NOFOLLOW_LINKS)) {
            return null;
        }
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || !file.equals(file.toRealPath())) {
            throw new IOException("请核对身份卡文件");
        }
        try (var input = Files.newInputStream(file, NOFOLLOW_LINKS)) {
            byte[] bytes = input.readNBytes(MAX_BYTES + 1);
            checkSize(bytes);
            return bytes;
        }
    }

    @FunctionalInterface
    interface Edit {
        byte[] apply(byte[] old) throws IOException;
    }

    void update(Edit edit) throws IOException {
        synchronized (WRITER) {
            Files.createDirectories(directory.getParent());
            if (!directory.getParent().toRealPath().equals(directory.getParent())) {
                throw new IOException("请使用本地个人档案目录");
            }
            // The first two writers may both see an empty profile. Lock before creating the private directory.
            try (var channel = FileChannel.open(directory.resolveSibling("identity.lock"), CREATE, WRITE, NOFOLLOW_LINKS);
                 var _ = channel.lock()) {
                if (Files.notExists(directory, NOFOLLOW_LINKS)) {
                    restrict(Files.createDirectory(directory), true);
                }
                checkDirectory();
                byte[] bytes = edit.apply(read());
                checkSize(bytes);
                Path temp = Files.createTempFile(directory, "save-", ".tmp");
                try {
                    restrict(temp, false);
                    Files.write(temp, bytes, NOFOLLOW_LINKS, WRITE);
                    Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } finally {
                    Files.deleteIfExists(temp);
                }
            }
        }
    }

    private void checkDirectory() throws IOException {
        if (!Files.isDirectory(directory, NOFOLLOW_LINKS) || !directory.equals(directory.toRealPath())) {
            throw new IOException("请核对本地身份卡目录");
        }
    }

    private static void checkSize(byte[] bytes) throws IOException {
        if (bytes.length > MAX_BYTES) {
            throw new IOException("本地身份卡档案过大");
        }
    }

    // Only new, empty entries are touched. Never change permissions on the player's profile.
    private static void restrict(Path temp, boolean folder) throws IOException {
        if (Files.getFileAttributeView(temp, PosixFileAttributeView.class, NOFOLLOW_LINKS) != null) {
            Files.setPosixFilePermissions(temp, PosixFilePermissions.fromString(folder ? "rwx------" : "rw-------"));
            return;
        }
        var acl = Files.getFileAttributeView(temp, AclFileAttributeView.class, NOFOLLOW_LINKS);
        if (acl == null) {
            throw new IOException("本目录不支持私有文件权限");
        }
        acl.setAcl(List.of(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(acl.getOwner())
                .setPermissions(EnumSet.allOf(AclEntryPermission.class)).build()));
    }
}
