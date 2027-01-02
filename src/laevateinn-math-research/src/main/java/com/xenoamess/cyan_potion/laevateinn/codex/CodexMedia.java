package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.provider.ChatDocument;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.WRITE;

/** A private, single-turn image grant. The app-server receives numbered snapshots, never source paths. */
public final class CodexMedia implements AutoCloseable {
    /** Native image_gen.imagegen limits the inline edit history to five images. */
    public static final int MAX_REFERENCES = 5;
    private static final String PROFILE = "media";
    private static final String PNG = "data:image/png;base64,";
    private static final byte[] SIGNATURE = {(byte) 137, 80, 78, 71, 13, 10, 26, 10};
    private final List<Picture> inputs;
    private final CodexDeviceLogin login;
    private record Snapshot(Picture picture, Object key) {
        boolean matches(Path path) throws IOException {
            return key.equals(RecoveryFiles.fileKey(path)) && RecoveryFiles.matches(path, picture.bytes);
        }
    }
    private final Map<Path, Snapshot> snapshots = new HashMap<>();
    private final Set<String> viewed = new HashSet<>(), completed = new HashSet<>();
    private final List<Picture> generated = new ArrayList<>();
    private Path workspace;
    private boolean started;
    private Status status = Status.NONE;

    public enum Status { NONE, VIEWED, GENERATING, GENERATED, FAILED, LIMITED, UNAVAILABLE }

    /** Null login means analysis only. Generation always requires a separate Codex device grant. */
    public CodexMedia(List<Picture> inputs, CodexDeviceLogin login) {
        this.inputs = List.copyOf(inputs);
        this.login = login;
        if (inputs.isEmpty() && login == null) throw new IllegalArgumentException("Missing input");
        if (login != null && inputs.size() > MAX_REFERENCES) throw new IllegalArgumentException("Too many references");
    }

    public boolean generation() { return login != null; }
    public List<Picture> results() { return List.copyOf(generated); }
    public Status status() { return status; }
    public int views() { return viewed.size(); }

    public static final class Picture {
        private final byte[] bytes;
        private final BufferedImage preview;

        private Picture(byte[] bytes) throws IOException {
            if (!Arrays.equals(SIGNATURE, Arrays.copyOf(bytes, SIGNATURE.length))) throw new IOException();
            try (var stream = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
                var decoder = ImageIO.getImageReadersByFormatName("PNG").next();
                try {
                    decoder.setInput(stream, true, true);
                    int width = decoder.getWidth(0), height = decoder.getHeight(0);
                    if (width <= 0 || height <= 0 || (long) width * height > Runtime.getRuntime().maxMemory() / 4)
                        throw new IOException("Image does not fit in memory");
                    preview = decoder.read(0);
                } finally {
                    decoder.dispose();
                }
            } catch (RuntimeException | OutOfMemoryError invalid) {
                throw new IOException("Cannot open image");
            }
            this.bytes = bytes;
        }

        public static Picture selected(ChatDocument document) throws IOException {
            if (document.kind() != ChatDocument.Kind.IMAGE) throw new IOException("Expected a picture");
            String value = document.image(1);
            if (!value.startsWith(PNG)) throw new IOException("Expected PNG");
            return new Picture(Base64.getDecoder().decode(value.substring(PNG.length())));
        }

        public BufferedImage preview() { return preview; }

        /** The local picker grants a directory. Neither an RPC nor a model message chooses an export name. */
        public String save(Path directory) throws IOException {
            var key = RecoveryFiles.fileKey(directory);
            if (!RecoveryFiles.attributes(directory).isDirectory()) throw new IOException();
            var file = directory.resolve("codex-" + UUID.randomUUID() + ".png");
            write(file);
            if (!key.equals(RecoveryFiles.fileKey(directory))) throw new IOException();
            return file.getFileName().toString();
        }

        private void write(Path file) throws IOException {
            Files.write(file, bytes, CREATE_NEW, WRITE, NOFOLLOW_LINKS);
            if (!RecoveryFiles.matches(file, bytes)) throw new IOException("Image write not verified");
        }

        @Override public String toString() { return "Picture[private]"; }
    }

    boolean enables(String feature) {
        return (generation() ? "image_generation" : "view_image").equals(feature);
    }

    // Legacy "read-only" permits reads outside the project. Only the named restricted profile is suitable.
    void prepare(Path work) throws IOException {
        if (workspace != null || !RecoveryFiles.attributes(work).isDirectory()) throw new IOException();
        workspace = work;
    }

    boolean verified(JsonNode config) {
        var profile = config.path("permissions").path(PROFILE);
        var fs = profile.path("filesystem");
        if (!PROFILE.equals(config.path("default_permissions").textValue()) || config.hasNonNull("sandbox_mode")
                || profile.hasNonNull("extends") || profile.hasNonNull("workspace_roots") || profile.hasNonNull("network")
                || profile.hasNonNull("credentials") || !"read".equals(fs.path(":workspace_roots").textValue())
                || fs.size() != (fs.has("glob_scan_max_depth") ? 2 : 1)) return false;
        for (String key : List.of("view_image", "image_generation")) {
            var value = config.path("features").path(key);
            if (!value.isBoolean() || enables(key) != value.booleanValue()) return false;
        }
        return true;
    }

    void login(CodexStdio rpc, CodexCapabilities capabilities) throws IOException {
        if (!generation() || capabilities.media() != this) throw new IOException();
        login.login(rpc, capabilities::valid);
    }

    void thread(Map<String, Object> params, Map<String, Object> config) throws IOException {
        if (workspace == null || started) throw new IOException();
        params.remove("sandbox");
        if (generation()) {
            // The original tool otherwise saves an extra copy outside the sandbox and reports its path.
            config.put("tools.image_generation.storage", "workspace");
            config.put("features.rollout_image_blobs", false);
            config.put("features.omit_app_server_notification_media", false);
        }
    }

    void verifyThread(JsonNode result, Path work) throws IOException {
        var roots = result.path("runtimeWorkspaceRoots");
        var profile = result.path("activePermissionProfile");
        if (!work.equals(workspace) || !PROFILE.equals(profile.path("id").textValue()) || profile.hasNonNull("extends")
                || !roots.isArray() || roots.size() != 1 || !work.toString().equals(roots.get(0).textValue()))
            throw new IOException("Media sandbox was not confirmed");
    }

    void start(Map<String, Object> params) throws IOException {
        if (started || workspace == null || !(params.get("input") instanceof List<?> parts)) throw new IOException();
        started = true;
        params.remove("sandboxPolicy");
        var sent = new ArrayList<Object>(parts);
        for (var picture : inputs) {
            if (enables("view_image")) {
                Path copy = workspace.resolve("image-" + (snapshots.size() + 1) + ".png");
                picture.write(copy);
                snapshots.put(copy, new Snapshot(picture, RecoveryFiles.fileKey(copy)));
            }
            sent.add(Map.of("type", "image", "url", PNG + Base64.getEncoder().encodeToString(picture.bytes),
                    "detail", "high"));
        }
        params.put("input", sent);
    }

    static boolean recognizes(JsonNode item) {
        return switch (item.path("type").asText("")) {
            case "imageView", "imageGeneration" -> true;
            default -> false;
        };
    }

    private boolean approvedCopy(JsonNode path) {
        if (!path.isTextual()) return false;
        try {
            Path key = Path.of(path.textValue());
            var snapshot = snapshots.get(key);
            return snapshot != null && snapshot.matches(key);
        } catch (IOException | RuntimeException badPath) {
            return false;
        }
    }

    /** Invoked only after the server has matched both the thread and turn. Never open a server-supplied path. */
    boolean item(JsonNode item, String method, boolean current) {
        String id = item.path("id").textValue();
        if (!started || id == null || id.isBlank() || item.hasNonNull("savedPath") || !recognizes(item)) return false;
        boolean begin = "item/started".equals(method);
        if ("imageView".equals(item.path("type").textValue())) {
            if (!approvedCopy(item.path("path"))) return false;
            if (!begin && current && viewed.add(id) && status == Status.NONE) status = Status.VIEWED;
            return true;
        }
        if (!generation()) return false;
        // Only inline history is approved for edits. The native tool lists filesystem references here.
        if (item.hasNonNull("inputImages") && (!item.path("inputImages").isArray()
                || !item.path("inputImages").isEmpty())) return false;
        if (!current || completed.contains(id)) return true;
        if (begin || "in_progress".equals(item.path("status").textValue())) {
            status = Status.GENERATING;
            return true;
        }
        completed.add(id);
        if (!"completed".equals(item.path("status").textValue()) || item.hasNonNull("failure")
                || !CodexAppServer.visibleProgress(item)) {
            status = "usageLimitExceeded".equals(item.at("/failure/type").textValue()) ? Status.LIMITED : Status.FAILED;
            return true;
        }
        try {
            if (item.hasNonNull("fileId") || !item.path("result").isTextual()) throw new IOException();
            generated.add(new Picture(Base64.getDecoder().decode(item.path("result").textValue())));
            status = Status.GENERATED;
        } catch (IOException | RuntimeException | OutOfMemoryError invalid) {
            status = Status.UNAVAILABLE;
        }
        return true;
    }

    @Override public void close() {
        // Keep durable session history and results. Remove only our own unchanged, single-link copies.
        snapshots.forEach((path, copy) -> {
            try {
                if (copy.matches(path)) Files.delete(path);
            } catch (IOException | SecurityException changed) {
                // The path disappeared, is unsafe, or is no longer accessible. Do not retry by name.
            }
        });
        snapshots.clear();
    }

    @Override public String toString() { return "CodexMedia[private]"; }
}
