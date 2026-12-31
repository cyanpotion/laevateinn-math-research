package com.xenoamess.cyan_potion.laevateinn.provider;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE_NEW;

/** A paper's private, portable copy of one sent message's attachments. */
public final class InstructionFiles {
    private static final JsonMapper JSON = JsonMapper.builder(JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxStringLength(Integer.MAX_VALUE).build())
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
            .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    private InstructionFiles() {}

    private record Index(int schema, UUID group, List<Item> documents) {}
    private record Item(String file, String title, ChatDocument.Kind kind, int page, int pages,
                        String sourceSha256, String sha256) {}

    // The display name and the contents of index.json never supply a path component.
    private static String name(int ordinal, ChatDocument.Kind kind) {
        return ordinal + switch (kind) {
            case PDF -> ".pdf";
            case IMAGE -> ".png";
            case TEXT -> ".txt";
        };
    }

    /** Publish all files before the instruction is submitted. Never replace an existing group. */
    public static void save(Path paperDirectory, UUID group, List<ChatDocument> docs) throws IOException {
        try {
            var documents = List.copyOf(docs);
            if (documents.isEmpty() || group == null) throw new IOException();
            Path parent = attachments(paperDirectory);
            directoryKey(paperDirectory.toAbsolutePath());
            ensureDirectory(parent.getParent());
            ensureDirectory(parent);
            Path destination = parent.resolve(group.toString());
            if (!Files.notExists(destination, NOFOLLOW_LINKS)) throw new IOException();
            var stage = new Folder(Files.createDirectory(parent.resolve("writing-" + UUID.randomUUID() + ".tmp")));
            try {
                restrict(stage.directory, true);
                var items = new ArrayList<Item>();
                for (var doc : documents) {
                    String file = name(items.size() + 1, doc.kind());
                    byte[] bytes = doc.snapshot();
                    stage.write(file, bytes);
                    items.add(new Item(file, doc.title(), doc.kind(), doc.page(), doc.pages(),
                            doc.digest(), ChatDocument.sha256(bytes)));
                }
                byte[] index = JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(new Index(1, group, items));
                stage.write("index.json", index);
                stage.write("index.sha256", checksum(index));
                stage.verify();
                Files.move(stage.directory, destination);
            } catch (IOException | RuntimeException failure) {
                stage.remove();
                throw failure;
            }
        } catch (IOException | RuntimeException failure) {
            throw problem(failure, "无法保存本篇研究稿的附件。");
        }
    }

    public static List<ChatDocument> read(Path paperDirectory, UUID group) throws IOException {
        try {
            var folder = new Folder(attachments(paperDirectory).resolve(group.toString()));
            return load(folder, group);
        } catch (IOException | RuntimeException failure) {
            throw problem(failure, "本篇研究稿的附件缺失、损坏或不可读。");
        }
    }

    /** Roll back only a freshly saved group whose instruction failed to commit. */
    public static void discard(Path paperDirectory, UUID group) throws IOException {
        try {
            var folder = new Folder(attachments(paperDirectory).resolve(group.toString()));
            load(folder, group);
            folder.remove();
        } catch (IOException | RuntimeException failure) {
            throw problem(failure, "无法撤销本次未发送的附件。");
        }
    }

    private static List<ChatDocument> load(Folder folder, UUID group) throws IOException {
        byte[] index = folder.read("index.json");
        if (!java.util.Arrays.equals(checksum(index), folder.read("index.sha256"))) throw new IOException();
        var saved = JSON.readValue(index, Index.class);
        if (saved.schema() != 1 || !group.equals(saved.group()) || saved.documents().isEmpty()) throw new IOException();
        var docs = new ArrayList<ChatDocument>();
        for (var item : saved.documents()) {
            String file = name(docs.size() + 1, item.kind());
            if (!file.equals(item.file()) || !item.sourceSha256().matches("[a-f0-9]{64}")) throw new IOException();
            byte[] bytes = folder.read(file);
            if (!ChatDocument.sha256(bytes).equals(item.sha256())) throw new IOException();
            var doc = ChatDocument.restore(item.title(), item.kind(), item.page(), bytes, item.sourceSha256());
            if (!doc.digest().equals(item.sourceSha256()) || doc.pages() != item.pages()) throw new IOException();
            docs.add(doc);
        }
        folder.verify();
        return List.copyOf(docs);
    }

    private static byte[] checksum(byte[] index) throws IOException {
        return (ChatDocument.sha256(index) + "  index.json\n").getBytes(US_ASCII);
    }

    private static Path attachments(Path paper) {
        return paper.toAbsolutePath().resolve("private/attachments");
    }

    private static Object directoryKey(Path path) throws IOException {
        var entry = RecoveryFiles.inspect(path);
        if (!entry.attributes().isDirectory()) throw new IOException();
        return entry.key();
    }

    private static void ensureDirectory(Path path) throws IOException {
        try {
            Files.createDirectory(path);
        } catch (FileAlreadyExistsException existing) {
            directoryKey(path);
            return;
        }
        directoryKey(path);
        restrict(path, true);
    }

    // Only restrict newly created, empty entries. Never change an existing player's permissions.
    private static void restrict(Path path, boolean directory) throws IOException {
        var posix = Files.getFileAttributeView(path, PosixFileAttributeView.class, NOFOLLOW_LINKS);
        if (posix != null) {
            posix.setPermissions(PosixFilePermissions.fromString(directory ? "rwx------" : "rw-------"));
            return;
        }
        var acl = Files.getFileAttributeView(path, AclFileAttributeView.class, NOFOLLOW_LINKS);
        if (acl == null) throw new IOException();
        acl.setAcl(List.of(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(acl.getOwner())
                .setPermissions(EnumSet.allOf(AclEntryPermission.class)).build()));
    }

    /** Track exact identities. Cleanup never traverses a tree or deletes an unrecognized entry. */
    private static final class Folder {
        private final Path directory;
        private final Object key;
        private final Map<Path, Object> files = new LinkedHashMap<>();

        Folder(Path directory) throws IOException {
            this.directory = directory;
            this.key = directoryKey(directory);
        }

        private void check() throws IOException {
            if (!key.equals(directoryKey(directory))) throw new IOException();
        }

        void write(String name, byte[] bytes) throws IOException {
            check();
            Path file = directory.resolve(name);
            try (var output = Files.newOutputStream(file, CREATE_NEW, NOFOLLOW_LINKS)) {
                files.put(file, RecoveryFiles.fileKey(file));
                restrict(file, false);
                output.write(bytes);
            }
            if (!RecoveryFiles.matches(file, bytes)) throw new IOException();
        }

        byte[] read(String name) throws IOException {
            check();
            Path file = directory.resolve(name);
            files.put(file, RecoveryFiles.fileKey(file));
            return RecoveryFiles.read(file);
        }

        void verify() throws IOException {
            check();
            try (var entries = Files.list(directory)) {
                if (entries.count() != files.size()) throw new IOException();
            }
            for (var file : files.entrySet()) {
                if (!file.getValue().equals(RecoveryFiles.fileKey(file.getKey()))) throw new IOException();
            }
            check();
        }

        void remove() throws IOException {
            verify();
            for (var file : files.entrySet()) {
                check();
                if (!file.getValue().equals(RecoveryFiles.fileKey(file.getKey()))) throw new IOException();
                Files.delete(file.getKey());
            }
            check();
            Files.delete(directory);
        }
    }

    // Parser and file-system exceptions can contain paths and private text.
    private static IOException problem(Exception failure, String message) {
        return failure instanceof InterruptedIOException || Thread.currentThread().isInterrupted()
                ? new InterruptedIOException("已取消处理附件。") : new IOException(message);
    }
}
