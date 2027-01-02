package com.xenoamess.cyan_potion.laevateinn.submission;

import com.fasterxml.jackson.databind.JsonNode;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.URI;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** The player signs in manually. Only trusted game code supplies expressions and upload selectors. */
public final class PortalBrowser implements AutoCloseable {
    private final Path profile;
    private final Object profileKey;
    private final URI origin;
    private final PortalCdp cdp;
    private final String world = "laevateinn-" + UUID.randomUUID();
    private final Thread shutdown = Thread.ofPlatform().unstarted(this::close);
    private Process browser;
    private String frame;
    private volatile boolean closed;

    private PortalBrowser(Path privateDirectory, URI origin) throws IOException {
        this.origin = origin;
        profile = Files.createTempDirectory(Files.createDirectories(privateDirectory).toRealPath(), "portal-");
        try {
            profileKey = RecoveryFiles.fileKey(profile);
            cdp = new PortalCdp();
        } catch (IOException | RuntimeException failure) {
            Files.deleteIfExists(profile);
            throw failure;
        }
    }

    public static PortalBrowser open(Path privateDirectory, URI destination) throws IOException {
        return open(privateDirectory, destination, executable(), false);
    }

    static PortalBrowser open(Path privateDirectory, URI destination, Path executable, boolean headless)
            throws IOException {
        URI origin = originOf(destination);
        if (headless && !"http".equals(origin.getScheme())) throw new IOException("无头浏览器只用于回环测试。");
        var window = new PortalBrowser(privateDirectory, origin);
        try {
            window.launch(executable, destination, headless);
            return window;
        } catch (IOException | RuntimeException failure) {
            window.close();
            throw failure;
        }
    }

    static URI originOf(URI url) throws IOException {
        if (url == null || url.getHost() == null || url.getScheme() == null || url.getUserInfo() != null
                || url.getPort() == 0 || url.getPort() > 65535) throw new IOException("投稿网址无效。");
        String host = url.getHost().toLowerCase(Locale.ROOT);
        String scheme = url.getScheme().toLowerCase(Locale.ROOT);
        boolean https = scheme.equals("https");
        if (!https && !(scheme.equals("http") && List.of("127.0.0.1", "localhost", "[::1]").contains(host))) {
            throw new IOException("投稿网址必须使用 HTTPS。");
        }
        int port = url.getPort();
        return URI.create(scheme + "://" + host + (port == -1 || port == (https ? 443 : 80) ? "" : ":" + port));
    }

    static Path executable() throws IOException {
        for (String base : List.of("ProgramFiles", "ProgramFiles(x86)", "LOCALAPPDATA")) {
            String path = System.getenv(base);
            if (path == null || path.isBlank()) continue;
            for (String app : List.of("Google/Chrome/Application/chrome.exe", "Microsoft/Edge/Application/msedge.exe")) {
                Path file = Path.of(path, app);
                if (file.isAbsolute() && Files.isRegularFile(file) && Files.isExecutable(file)) return file;
            }
        }
        for (String path : List.of("/usr/bin/google-chrome", "/usr/bin/chromium", "/usr/bin/microsoft-edge")) {
            if (Files.isExecutable(Path.of(path))) return Path.of(path);
        }
        throw new IOException("没有找到可用的 Chrome 或 Edge 浏览器。");
    }

    private synchronized void launch(Path executable, URI destination, boolean headless) throws IOException {
        Runtime.getRuntime().addShutdownHook(shutdown);
        boolean edge = executable.getFileName().toString().toLowerCase(Locale.ROOT).contains("edge");
        var command = new ArrayList<>(List.of(executable.toString(), "--user-data-dir=" + profile,
                "--remote-debugging-address=127.0.0.1", "--remote-debugging-port=0",
                "--no-first-run", "--no-default-browser-check", "--disable-background-networking",
                "--disable-background-mode", "--disable-extensions", "--disable-sync", "--new-window",
                edge ? "--inprivate" : "--incognito"));
        if ("http".equals(origin.getScheme())) {
            command.add("--no-proxy-server");
            command.add("--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1, EXCLUDE localhost, EXCLUDE [::1]");
        }
        if (headless) command.add("--headless=new");
        command.add("about:blank");
        var builder = new ProcessBuilder(command).directory(profile.toFile())
                .redirectError(ProcessBuilder.Redirect.DISCARD).redirectOutput(ProcessBuilder.Redirect.DISCARD);
        builder.environment().remove("LAEVATEINN_REALTIME_API_KEY");
        // Leave Windows' USERPROFILE intact so Chromium can identify its default data directory.
        for (String key : List.of("HOME", "APPDATA", "LOCALAPPDATA", "TEMP", "TMP", "TMPDIR",
                "XDG_CONFIG_HOME", "XDG_CACHE_HOME")) {
            builder.environment().put(key, profile.toString());
        }
        browser = builder.start();
        browser.getOutputStream().close();
        cdp.connect(browser, profile);
        cdp.onDisconnect(this::close);
        var navigation = cdp.call("Page.navigate", Map.of("url", destination.toASCIIString()));
        frame = navigationFrame(navigation);
        // Page.navigate may acknowledge before the old (blank) document has been replaced.
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (cdp.call("Page.getFrameTree", Map.of()).at("/frameTree/frame/url").asText().startsWith("about:blank")) {
            if (System.nanoTime() >= deadline) throw new NavigationFailure("打开投稿页面超时，请稍后重新打开。");
            try {
                Thread.sleep(50);
            } catch (InterruptedException stop) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("打开投稿页面已取消。");
            }
        }
    }

    // Only fixed diagnostics may be persisted in the conversation. Chromium errors
    // can include the original URL, private query parameters or a local filename.
    private static final class NavigationFailure extends IOException {
        @java.io.Serial private static final long serialVersionUID = 1L;

        private NavigationFailure(String message) { super(message); }
    }

    public static String openingFailure(Throwable problem) {
        return problem instanceof NavigationFailure ? problem.getMessage()
                : "浏览器未连接，请检查 Chrome 或 Edge 与期刊网址。";
    }

    static String navigationFrame(JsonNode result) throws IOException {
        if (result.path("isDownload").asBoolean()) {
            throw new NavigationFailure("链接指向文件下载，请改用期刊的投稿表单网址。");
        }
        if (result.has("errorText")) {
            throw new NavigationFailure(switch (result.path("errorText").asText("")) {
                case "net::ERR_ABORTED" -> "浏览器中止了页面加载，请重新打开投稿入口。";
                case "net::ERR_NAME_NOT_RESOLVED" -> "无法解析期刊域名，请核对投稿网址和网络。";
                case "net::ERR_TIMED_OUT", "net::ERR_CONNECTION_TIMED_OUT" -> "连接期刊网站超时，请稍后再试。";
                case "net::ERR_CONNECTION_REFUSED" -> "期刊网站拒绝连接，请核对网址和网络。";
                case "net::ERR_INTERNET_DISCONNECTED" -> "网络已断开，请联网后重新打开投稿入口。";
                default -> "浏览器报告页面加载失败，请核对网址与网络连接。";
            });
        }
        var id = result.path("frameId").textValue();
        if (id == null || id.isBlank()) throw new NavigationFailure("浏览器未返回页面标识，请重新打开投稿入口。");
        return id;
    }

    public URI origin() {
        return origin;
    }

    public boolean alive() {
        return !closed && browser.isAlive() && cdp.alive();
    }

    public synchronized JsonNode evaluate(String expression) throws IOException {
        return execute(expression, true).path("value");
    }

    private JsonNode execute(String expression, boolean byValue) throws IOException {
        if (!alive()) throw new IOException("请重新打开投稿浏览器。");
        // Check the live URL in the same isolated context and task as the operation, including after SSO.
        int context = cdp.call("Page.createIsolatedWorld", Map.of("frameId", frame, "worldName", world))
                .path("executionContextId").asInt();
        if (context <= 0) throw new IOException("无法隔离投稿页面。");
        String source = """
                (() => {
                  if (location.origin !== %s || location.protocol !== %s) throw new Error('outside portal');
                  return (
                    %s
                  );
                })()
                """.formatted(PortalCdp.JSON.writeValueAsString(origin.toASCIIString()),
                PortalCdp.JSON.writeValueAsString(origin.getScheme() + ":"), expression);
        var response = cdp.call("Runtime.evaluate", Map.of("contextId", context,
                "expression", source, "returnByValue", byValue, "awaitPromise", true));
        if (response.has("exceptionDetails") || !response.has("result")) {
            throw new IOException("请返回原投稿网站的表单页，确认登录后重新检查。");
        }
        return response.path("result");
    }

    public synchronized void attach(String selector, Path file) throws IOException {
        attachChecked("""
                (() => {
                  const matches = document.querySelectorAll(%s);
                  return matches.length === 1 ? matches[0] : null;
                })()
                """.formatted(PortalCdp.JSON.writeValueAsString(selector)), file);
    }

    synchronized void attachChecked(String expression, Path file) throws IOException {
        Path real = file.toAbsolutePath().normalize();
        try {
            if (real.startsWith(profile) || !Files.isReadable(real)
                    || !RecoveryFiles.inspect(real).attributes().isRegularFile()) throw new IOException();
        } catch (IOException refused) {
            throw new IOException("无法读取已确认的附件。");
        }
        // Bind the checked node itself so a later replacement cannot inherit the upload.
        var input = execute("""
                (() => {
                  const node = (%s);
                  return node instanceof HTMLInputElement && node.type === 'file' && !node.matches(':disabled')
                    && !node.webkitdirectory && node.isConnected && node.ownerDocument === document ? node : null;
                })()
                """.formatted(expression), false);
        String id = input.path("objectId").textValue();
        if (id == null) throw new IOException("附件栏已变化或不可用，请重新检查。");
        try {
            String path = real.toString();
            // On Windows Chromium can report a selected but unreadable, zero-byte file past MAX_PATH.
            if (java.io.File.separatorChar == '\\' && path.length() >= 260 && !path.startsWith("\\\\?\\")) {
                path = path.startsWith("\\\\") ? "\\\\?\\UNC\\" + path.substring(2) : "\\\\?\\" + path;
            }
            cdp.call("DOM.setFileInputFiles", Map.of("objectId", id, "files", List.of(path)));
        } finally {
            try {
                cdp.call("Runtime.releaseObject", Map.of("objectId", id));
            } catch (IOException ignored) {
                // A change handler may already have navigated away.
            }
        }
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        boolean interrupted = Thread.interrupted();
        try {
            var children = browserChildren();
            cdp.close();
            if (browser != null) {
                try {
                    browser.waitFor(2, TimeUnit.SECONDS);
                } catch (InterruptedException stop) {
                    interrupted = true;
                }
                if (browser.isAlive()) browser.destroyForcibly();
                children.stream().filter(ProcessHandle::isAlive).forEach(ProcessHandle::destroyForcibly);
            }
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            do {
                try {
                    if ((browser == null || !browser.isAlive()) && profileKey.equals(RecoveryFiles.fileKey(profile))) {
                        removeProfileEntry(profile);
                        return;
                    }
                } catch (IOException | DirectoryIteratorException locked) {
                    // Windows sometimes releases the browser's files after the process exits.
                }
                try {
                    Thread.sleep(100);
                } catch (InterruptedException stop) {
                    interrupted = true;
                }
            } while (System.nanoTime() < deadline);
            System.getLogger(PortalBrowser.class.getName()).log(System.Logger.Level.WARNING,
                    "未能清理投稿浏览器临时目录，请退出浏览器后检查。");
        } finally {
            try {
                Runtime.getRuntime().removeShutdownHook(shutdown);
            } catch (IllegalStateException ignored) {
                // JVM shutdown is already running.
            }
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    private List<ProcessHandle> browserChildren() {
        if (browser == null || !browser.isAlive()) return List.of();
        String executable = browser.info().command().orElse(null);
        if (executable == null) return List.of();
        return browser.descendants().filter(child -> executable.equals(child.info().command().orElse(null))).toList();
    }

    // Never descend into a profile symlink or a Windows junction, even during failed startup.
    private static void removeProfileEntry(Path path) throws IOException {
        var attrs = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (attrs.isDirectory() && !attrs.isOther() && !attrs.isSymbolicLink()
                && (java.io.File.separatorChar != '\\'
                || ((int) Files.getAttribute(path, "dos:attributes", LinkOption.NOFOLLOW_LINKS) & 0x400) == 0)) {
            try (var entries = Files.newDirectoryStream(path)) {
                for (Path entry : entries) removeProfileEntry(entry);
            }
        }
        Files.deleteIfExists(path);
    }
}
