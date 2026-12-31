package com.xenoamess.cyan_potion.laevateinn.reproduce;

import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Predicate;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Read-only inventory of a local paper project. Even Git metadata is treated as ordinary bytes. */
public final class ProjectFiles {
    private ProjectFiles() {}

    /** Check the entire tree before selecting files. Names are relative to root in slash order. */
    public static Map<String, Source> scan(Path root, Predicate<String> include) throws IOException {
        return scan(root, include, null);
    }

    /** Skip one root-relative runtime directory. Check the directory itself, including link safety. */
    public static Map<String, Source> scan(Path root, Predicate<String> include, String runtime) throws IOException {
        Path base = root.toAbsolutePath();
        var first = RecoveryFiles.inspect(base);
        if (!first.attributes().isDirectory()) throw new IOException("论文工程根路径不是目录。");
        var directories = new ArrayList<Node>();
        directories.add(new Node(base, null, first));
        var files = new TreeMap<String, Node>();
        for (int i = 0; i < directories.size(); i++) {
            Node directory = directories.get(i);
            directory.verifyPath();
            try (var children = Files.newDirectoryStream(directory.path)) {
                for (Path child : children) {
                    if (!directory.path.equals(child.getParent()) || !child.startsWith(base)) {
                        throw new IOException("文件越出论文工程目录。");
                    }
                    String name = base.relativize(child).toString().replace(File.separatorChar, '/');
                    if (name.indexOf('\\') >= 0 || name.indexOf(':') >= 0 || !base.resolve(name).equals(child)) {
                        throw new IOException("无法唯一表示论文工程内的相对路径。");
                    }
                    var node = new Node(child, directory, RecoveryFiles.inspect(child));
                    if (name.equalsIgnoreCase(runtime)) {
                        if (!node.initial.attributes().isDirectory()) throw new IOException("本机运行目录不正确。");
                        continue;
                    }
                    if (node.initial.attributes().isDirectory()) directories.add(node);
                    else if (files.putIfAbsent(name, node) != null) throw new IOException("论文工程内的文件重名。");
                }
            } catch (DirectoryIteratorException failure) {
                throw failure.getCause();
            }
        }
        var selected = new TreeMap<String, Source>();
        for (var file : files.entrySet()) {
            if (include.test(file.getKey())) selected.put(file.getKey(), new Source(file.getValue()));
        }
        // A later selection or read may have invalidated a previously scanned entry.
        for (Node directory : directories) directory.verify();
        for (Node file : files.values()) file.verify();
        return Collections.unmodifiableSortedMap(selected);
    }

    private record Node(Path path, Node parent, RecoveryFiles.Entry initial) {
        void verify() throws IOException {
            RecoveryFiles.verifyPath(path, List.of(initial));
        }

        void verifyPath() throws IOException {
            var expected = new ArrayList<RecoveryFiles.Entry>();
            for (Node node = this; node != null; node = node.parent) expected.add(node.initial);
            RecoveryFiles.verifyPath(path, expected.reversed());
        }
    }

    /** Metadata from the first pass and a repeatable stream from the same local file. */
    public static final class Source {
        private final Node file;
        private final String sha256;

        private Source(Node file) throws IOException {
            this.file = file;
            var digest = SnapshotZip.sha256();
            write(new DigestOutputStream(OutputStream.nullOutputStream(), digest));
            sha256 = HexFormat.of().formatHex(digest.digest());
        }

        public void verifyStable() throws IOException {
            file.verifyPath();
        }

        public String sha256() {
            return sha256;
        }

        public long size() {
            return file.initial.attributes().size();
        }

        /** Leave the stream open. The ZIP writer must compare the emitted bytes with sha256() before publishing. */
        public void write(OutputStream out) throws IOException {
            file.verifyPath();
            try (var in = Files.newInputStream(file.path, NOFOLLOW_LINKS)) {
                long remaining = size();
                byte[] buffer = new byte[(int) Math.min(remaining, 64 * 1024)];
                while (remaining > 0) {
                    int n = in.read(buffer, 0, (int) Math.min(remaining, buffer.length));
                    if (n < 0) throw new IOException("读取期间论文工程文件缩短。");
                    out.write(buffer, 0, n);
                    remaining -= n;
                }
                if (in.read() != -1) throw new IOException("读取期间论文工程文件增长。");
                file.verifyPath();
            }
        }
    }
}
