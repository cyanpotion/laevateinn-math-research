package com.xenoamess.cyan_potion.laevateinn.lean;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.BooleanNode;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;
import java.io.File;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.TreeSet;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE_NEW;

/** Resolves Lean preferences and pins individual papers without changing Elan or running Lean. */
public final class LeanToolchains {
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private static final String ORIGIN = "leanprover/lean4:";
    private static final String CACHE = "lean-stable.txt";
    private static final String VERSION = "v4\\.(?:0|[1-9]\\d{0,7})\\.(?:0|[1-9]\\d{0,7})";
    private static final Pattern RELEASE = Pattern.compile(VERSION);
    private static final Pattern EXPLICIT = Pattern.compile(VERSION + "(?:-rc[1-9]\\d{0,7})?");
    private static final Comparator<String> NEWEST_RELEASE_FIRST = Comparator
            .comparingInt((String v) -> Integer.parseInt(v.substring(3, v.lastIndexOf('.'))))
            .thenComparingInt(v -> Integer.parseInt(v.substring(v.lastIndexOf('.') + 1)))
            .reversed();
    private static final URI ELAN = URI.create("https://release.lean-lang.org/");
    private static final URI RELEASES = URI.create("https://api.github.com/repos/leanprover/lean4/releases?per_page=30");

    private LeanToolchains() {
    }

    /** Persist this preference in the game's settings or the paper's opening choices. */
    public record Selection(String version, String localRoot) {
        public Selection {
            version = normalize(version);
            if (localRoot == null || !localRoot.isEmpty() && (version.equals("stable")
                    || !Path.of(localRoot).isAbsolute() || localRoot.startsWith("\\\\") || localRoot.startsWith("//"))) {
                throw new IllegalArgumentException("本机工具链需指定本地绝对路径和确切版本");
            }
        }

        /** Explicit RC and dated nightly choices should carry a visible warning. */
        public boolean prerelease() {
            return !version.equals("stable") && !RELEASE.matcher(version).matches();
        }
    }

    /** Default choice for a new paper. */
    public static Selection latest() {
        return choose("stable");
    }

    /** Accepts stable, a release, a numbered RC, or a dated nightly from the Lean 4 origin. */
    public static Selection choose(String version) {
        return new Selection(version, "");
    }

    /** The directory containing bin is private machine configuration, separate from the paper lock. */
    public static Selection local(String version, Path root) {
        if (root == null || !root.isAbsolute()) throw new IllegalArgumentException("请指定本机工具链绝对路径");
        return new Selection(version, root.normalize().toString());
    }

    private static String normalize(String input) {
        if (input == null) throw new IllegalArgumentException("请指定 Lean 版本");
        String tag = input.strip();
        if (tag.startsWith(ORIGIN)) {
            tag = tag.substring(ORIGIN.length());
        }
        if (tag.startsWith("4.")) {
            tag = "v" + tag;
        }
        if (tag.equals("stable") || EXPLICIT.matcher(tag).matches()) {
            return tag;
        }
        if (tag.matches("nightly-\\d{4}-\\d{2}-\\d{2}")) {
            try {
                LocalDate.parse(tag.substring("nightly-".length()));
                return tag;
            } catch (DateTimeParseException e) {
                throw new IllegalArgumentException("无效的 Lean 每日构建日期", e);
            }
        }
        throw new IllegalArgumentException("请指定 stable、确切的 Lean 4 版本或带日期的 nightly");
    }

    private static String exact(String version) {
        String tag = normalize(version);
        if (tag.equals("stable")) {
            throw new IllegalArgumentException("不能锁定浮动的 Lean 版本");
        }
        return ORIGIN + tag;
    }

    /**
     * A snapshot of stable versions, newest first. checkedAt is null before the first check.
     * Verification is ephemeral so restoring a cached snapshot never certifies it as current.
     */
    public record Catalog(List<String> versions, Instant checkedAt, @JsonIgnore boolean verified) {
        public Catalog {
            versions = List.copyOf(versions);
            if (verified && (checkedAt == null || versions.isEmpty()
                    || !RELEASE.matcher(versions.getFirst()).matches())) {
                throw new IllegalArgumentException("未核实 Lean 正式版本");
            }
        }

        /** Only a check completed in this session can establish the current release. */
        public Optional<String> latestStable() {
            return verified ? Optional.of(versions.getFirst()) : Optional.empty();
        }
    }

    /** Initial state before the first successful release check. */
    public static Catalog offline() {
        return new Catalog(List.of(), null, false);
    }

    /** Keep version history visible after a failed check without treating it as current. */
    public static Catalog offline(Catalog previous) {
        return new Catalog(previous.versions(), previous.checkedAt(), false);
    }

    /** Display the last successful check without treating a saved value as fresh release evidence. */
    public static Catalog cached(Path profile) {
        try {
            var bytes = ProfileFiles.read(profile, "studio", CACHE, 128);
            if (bytes.isPresent()) {
                String[] fields = new String(bytes.get(), UTF_8).split("\t", -1);
                if (fields.length == 2 && RELEASE.matcher(fields[0]).matches()) {
                    Instant checkedAt = Instant.parse(fields[1]);
                    if (!checkedAt.isBefore(Instant.EPOCH) && !checkedAt.isAfter(Instant.now())) {
                        return new Catalog(List.of(fields[0]), checkedAt, false);
                    }
                }
            }
        } catch (IOException | RuntimeException invalid) {
            // A damaged display cache must not prevent the player from opening the room.
        }
        return offline();
    }

    /** Persist only the confirmed stable tag and time, separately from the player's Lean preference. */
    public static void saveCache(Path profile, Catalog fresh) throws IOException {
        String tag = fresh.latestStable().orElseThrow(() -> new IOException("本次未确认 Lean 正式版。"));
        ProfileFiles.update(profile, "studio", CACHE, current -> (tag + "\t" + fresh.checkedAt()).getBytes(UTF_8));
    }

    /** Blocking metadata refresh for a background worker. Fetches no executables, credentials or project data. */
    public static Catalog fetchOfficial() throws IOException, InterruptedException {
        return fetchOfficial(ProxySelector.getDefault());
    }

    /** Refresh both fixed HTTPS sources through the player's current selector. Null selects direct access. */
    public static Catalog fetchOfficial(ProxySelector proxy) throws IOException, InterruptedException {
        return fetchOfficial(proxy, LeanToolchains::send);
    }

    @FunctionalInterface
    interface Sender {
        byte[] get(HttpClient client, HttpRequest request) throws IOException, InterruptedException;
    }

    static Catalog fetchOfficial(ProxySelector proxy, Sender sender) throws IOException, InterruptedException {
        return verify(get(proxy, ELAN, sender), get(proxy, RELEASES, sender), Instant.now());
    }

    // HttpClient can silently connect directly on an empty or SOCKS route. Pin the first
    // decision for this host only, and consult the live selector again for the other host.
    private static ProxySelector route(ProxySelector selector, URI endpoint) throws IOException {
        if (selector == null) return HttpClient.Builder.NO_PROXY;
        try {
            var routes = selector.select(endpoint);
            if (routes != null && !routes.isEmpty()) {
                Proxy first = routes.getFirst();
                if (first == Proxy.NO_PROXY) return HttpClient.Builder.NO_PROXY;
                if (first != null && first.type() == Proxy.Type.HTTP
                        && first.address() instanceof InetSocketAddress address) {
                    return ProxySelector.of(address);
                }
            }
        } catch (RuntimeException unavailable) {
            // Selector failures may include a private proxy setting.
        }
        throw new IOException("无法使用所选代理核对 Lean 发布记录，请检查网络设置。");
    }

    private static JsonNode get(ProxySelector proxy, URI endpoint, Sender sender)
            throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(endpoint)
                .timeout(Duration.ofSeconds(20))
                .header("User-Agent", "Laevateinn-Lean-Toolchains")
                .header("Accept", "application/json")
                .header("Cache-Control", "no-cache")
                .build();
        try (var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(6))
                .proxy(route(proxy, endpoint)).followRedirects(HttpClient.Redirect.NEVER).build()) {
            byte[] body = sender.get(client, request);
            try {
                return JSON.readTree(body);
            } catch (IOException invalid) {
                throw new IOException("无法识别 Lean 发布记录");
            }
        }
    }

    private static byte[] send(HttpClient client, HttpRequest request) throws IOException, InterruptedException {
        HttpResponse<byte[]> response;
        try {
            response = client.send(request, HttpResponse.BodyHandlers.limiting(
                    HttpResponse.BodyHandlers.ofByteArray(), 16 * 1024 * 1024));
        } catch (IOException | RuntimeException unavailable) {
            throw new IOException("未能连接 Lean 发布服务，请检查网络和代理设置。");
        }
        if (response.statusCode() != 200) {
            throw new IOException("Lean 发布记录不可用，HTTP " + response.statusCode());
        }
        return response.body();
    }

    static Catalog verify(JsonNode elan, JsonNode github, Instant checkedAt) throws IOException {
        if (!elan.path("stable").isArray() || !github.isArray()) {
            throw new IOException("无法识别 Lean 发布记录");
        }
        var stable = new TreeSet<>(NEWEST_RELEASE_FIRST);
        var published = new TreeSet<>(NEWEST_RELEASE_FIRST);
        // An ambiguous tag remains unusable even when a second record claims it is stable.
        // Keep it in the ranking until the two newest versions have been compared: discarding
        // the head early could silently assign an older compiler to a new paper.
        var disputed = new HashSet<String>();
        for (var entry : elan.path("stable")) {
            String tag = entry.path("name").asText();
            if (RELEASE.matcher(tag).matches()) {
                stable.add(tag);
                // Elan's stable channel need not repeat the release flags. Honor them if present.
                if ((entry.has("draft") && !BooleanNode.FALSE.equals(entry.path("draft")))
                        || (entry.has("prerelease") && !BooleanNode.FALSE.equals(entry.path("prerelease")))) {
                    disputed.add(tag);
                }
            }
        }
        for (var entry : github) {
            String tag = entry.path("tag_name").asText();
            if (!RELEASE.matcher(tag).matches()) continue;
            if (BooleanNode.FALSE.equals(entry.path("draft"))
                    && BooleanNode.FALSE.equals(entry.path("prerelease"))) {
                published.add(tag);
            } else {
                disputed.add(tag);
            }
        }
        if (stable.isEmpty() || published.isEmpty() || !stable.first().equals(published.first())
                || disputed.contains(stable.first())) {
            throw new IOException("Elan 正式通道与 Lean 官方发布记录未能共同确认最新正式版");
        }
        stable.retainAll(published);
        stable.removeAll(disputed);
        return new Catalog(List.copyOf(stable), checkedAt, true);
    }

    /** An exact choice is a requested version only. Installation and replay are separate checks. */
    public static Optional<String> resolve(Selection choice, Catalog catalog) {
        return choice.version().equals("stable")
                ? catalog.latestStable().map(LeanToolchains::exact) : Optional.of(exact(choice.version()));
    }

    /** Existing lock wins. For a new paper, a non-null override takes precedence over global settings. */
    public static Optional<String> resolveForPaper(Path paperRoot, Selection global, Selection paperOverride,
                                                   Catalog catalog) throws IOException {
        return readLock(paperRoot).or(() -> resolve(paperOverride == null ? global : paperOverride, catalog));
    }

    /**
     * Fix a previously unresolved choice in the paper's Git history. Return the existing pin when
     * present, irrespective of the current global default. A concurrent creation must not be replaced.
     */
    public static String pinPending(PaperStore store, String paperId, Selection choice, Catalog catalog)
            throws IOException {
        var existing = readLock(store.open(paperId).directory());
        if (existing.isPresent()) return existing.get();
        String pin = resolve(choice, catalog).orElseThrow(() ->
                new IOException("本次尚未确认最新正式版，请稍后再试或为本篇选择确切的 Lean 版本。"));
        store.saveEvidence(paperId, "lean/lean-toolchain", Optional.empty(), (pin + "\n").getBytes(UTF_8));
        return pin;
    }

    /** Reads the paper's exact pin. Floating channels and unsafe imports require manual review. */
    public static Optional<String> readLock(Path paperRoot) throws IOException {
        Path root = paperRoot.toAbsolutePath().normalize();
        // An unopened paper can be missing, but its existing parent must not redirect its first pin.
        Path existing = root;
        while (existing.getParent() != null && Files.notExists(existing, NOFOLLOW_LINKS)) {
            existing = existing.getParent();
        }
        if (!Files.isDirectory(existing, NOFOLLOW_LINKS) || !existing.toRealPath().equals(existing)) {
            throw new IOException("无法安全读取论文目录中的 Lean 版本");
        }
        Path project = root.resolve("lean");
        if (existing.equals(root)) {
            checkSpelling(root, "lean");
            if (Files.isDirectory(project, NOFOLLOW_LINKS)) checkSpelling(project, "lean-toolchain");
        }
        return readPin(project);
    }

    // Windows Path.equals ignores case. A Linux workspace can even contain both spellings.
    // Reject either ambiguity before treating the lock as missing or creating a second pin.
    private static void checkSpelling(Path parent, String expected) throws IOException {
        RecoveryFiles.attributes(parent);
        try (var entries = Files.newDirectoryStream(parent)) {
            for (Path entry : entries) {
                String name = entry.getFileName().toString();
                if (name.equalsIgnoreCase(expected) && !name.equals(expected)) {
                    throw new IOException("请核对本篇 lean 目录及 lean-toolchain 文件名的大小写，保留原有版本锁。");
                }
            }
        } catch (DirectoryIteratorException unreadable) {
            throw unreadable.getCause();
        }
    }

    static Optional<String> readPin(Path directory) throws IOException {
        Path file = directory.resolve("lean-toolchain");
        if (Files.notExists(directory, NOFOLLOW_LINKS)) {
            return Optional.empty();
        }
        Path parent = directory.toAbsolutePath().getParent().toRealPath();
        if (!Files.isDirectory(directory, NOFOLLOW_LINKS)
                || !directory.toRealPath().equals(parent.resolve(directory.getFileName()))) {
            throw new IOException("无法安全读取 Lean 目录");
        }
        if (Files.notExists(file, NOFOLLOW_LINKS)) {
            return Optional.empty();
        }
        try {
            // A hard-linked pin can silently change when a different workspace updates its lock.
            return Optional.of(exact(new String(RecoveryFiles.read(file, 256), UTF_8)));
        } catch (IOException unsafe) {
            throw new IOException("无法安全读取 lean-toolchain，请核对文件是否独立、完整并且未被修改。");
        } catch (IllegalArgumentException invalid) {
            throw new IOException("请先核实 lean-toolchain 中的确切版本");
        }
    }

    /** Idempotent first pin. Upgrades must be staged and replayed separately. */
    public static void lock(Path paperRoot, String version) throws IOException {
        String pin = exact(version);
        var current = readLock(paperRoot);
        if (current.isPresent()) {
            if (current.get().equals(pin)) {
                return;
            }
            throw new FileAlreadyExistsException("本篇已有版本锁，请在副本中核验升级");
        }
        Path directory = Files.createDirectories(paperRoot.toAbsolutePath().normalize().resolve("lean"));
        Files.writeString(directory.resolve("lean-toolchain"), pin + "\n", CREATE_NEW);
    }

    private static int compareInstalled(String a, String b) {
        // Dated nightlies sort after every v4 tag, newest date first.
        if (a.startsWith("nightly-") || b.startsWith("nightly-")) return b.compareTo(a);
        int left = a.indexOf("-rc"), right = b.indexOf("-rc");
        if (left < 0 && right < 0) return NEWEST_RELEASE_FIRST.compare(a, b);
        if (left < 0) return -1;
        if (right < 0) return 1;
        int base = NEWEST_RELEASE_FIRST.compare(a.substring(0, left), b.substring(0, right));
        return base != 0 ? base : Integer.compare(Integer.parseInt(b.substring(right + 3)),
                Integer.parseInt(a.substring(left + 3)));
    }

    /** Locally discoverable exact Elan installations. No invocation of proxies or project scripts. */
    public static List<Selection> installed() {
        String home = System.getenv("ELAN_HOME");
        return installed(home == null || home.isBlank() ? Path.of(System.getProperty("user.home"), ".elan")
                : Path.of(home));
    }

    static List<Selection> installed(Path elanHome) {
        String prefix = "leanprover--lean4---";
        try (var entries = Files.list(elanHome.resolve("toolchains"))) {
            return entries.filter(path -> path.getFileName().toString().regionMatches(File.separatorChar == '\\',
                            0, prefix, 0, prefix.length()))
                    .filter(path -> Files.isDirectory(path, NOFOLLOW_LINKS))
                    .filter(path -> LeanEnvironment.binary(path, "lean").isPresent())
                    .map(path -> {
                        try {
                            return Optional.of(local(path.getFileName().toString().substring(prefix.length()), path));
                        } catch (IllegalArgumentException ignored) {
                            return Optional.<Selection>empty();
                        }
                    }).flatMap(Optional::stream)
                    .sorted(Comparator.comparing(Selection::version, LeanToolchains::compareInstalled)
                            // Replay takes the first matching tag. Prefer the same canonical folder as inventory.
                            .thenComparing(choice -> !Path.of(choice.localRoot()).endsWith(prefix + choice.version()))
                            .thenComparing(Selection::localRoot))
                    .toList();
        } catch (IOException | java.io.UncheckedIOException ignored) {
            return List.of();
        }
    }
}
