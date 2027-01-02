package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.SourceDataLine;
import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Local playback of confirmed, visible dialogue only. Never issues a model request. */
final class StudioVoice implements AutoCloseable {
    record Options(boolean enabled, int volume, int speed, boolean room, boolean research) {
        static final Options OFF = new Options(false, 60, 100, true, true);
        Options {
            if (volume < 0 || volume > 100 || speed < 60 || speed > 160)
                throw new IllegalArgumentException("Volume or speed out of range");
        }

        String settings() {
            return "enabled=" + enabled + "\nvolume=" + volume + "\nspeed=" + speed
                    + "\nroom=" + room + "\nresearch=" + research + "\n";
        }

        static Options parse(String text) {
            var keys = new java.util.HashMap<String, String>();
            for (String line : text.lines().toList()) {
                if (line.isBlank() || line.stripLeading().startsWith("#")) continue;
                String[] pair = line.split("=", 2);
                if (pair.length != 2 || keys.put(pair[0].strip(), pair[1].strip()) != null)
                    throw new IllegalArgumentException();
            }
            if (keys.size() != 5) throw new IllegalArgumentException();
            return new Options(flag(keys.get("enabled")), Integer.parseInt(keys.get("volume")),
                    Integer.parseInt(keys.get("speed")), flag(keys.get("room")), flag(keys.get("research")));
        }

        private static boolean flag(String value) {
            if ("true".equalsIgnoreCase(value)) return true;
            if ("false".equalsIgnoreCase(value)) return false;
            throw new IllegalArgumentException();
        }

        static Options read(Path profile) {
            try {
                return ProfileFiles.read(profile, "studio", "voice.txt", 4096)
                        .map(b -> parse(new String(b, UTF_8))).orElse(OFF);
            } catch (IOException | IllegalArgumentException invalid) {
                return OFF;
            }
        }
    }

    private static final Pattern SKIP = Pattern.compile(
            "(?s)```.*?(?:```|\\z)|`[^`\\n]*(?:`|\\n|\\z)|\\$\\$.*?(?:\\$\\$|\\z)"
            + "|\\$[^$\\n]*(?:\\$|\\n|\\z)|\\\\\\[.*?(?:\\\\]|\\z)|\\\\\\(.*?(?:\\\\\\)|\\z)"
            + "|https?://[^\\s）)]+|\\[\\d+(?:[,–-]\\d+)*\\]|[*#_`]");
    private static final AudioFormat FORMAT = new AudioFormat(KokoroWorker.RATE, 16, 1, true, false);
    private final ExecutorService engine = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("studio-speech").factory());
    private final ExecutorService device = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("studio-voice-output").factory());
    private final ScheduledExecutorService watchdog = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("studio-voice-watchdog").factory());
    private final AtomicLong generation = new AtomicLong();
    private final Path root;
    private volatile Process worker;
    private volatile java.util.concurrent.CompletableFuture<Void> cleanup;

    private static void discardWorkerFiles(Path scratch) {
        // The native loader cannot delete loaded DLLs on Windows. Clean only this child's directory.
        try (var files = Files.walk(scratch)) {
            for (var path : files.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
        } catch (IOException inUse) {
            // The operating system may still hold a file. Never touch another worker's files.
        }
    }
    private volatile boolean closed;
    private DataOutputStream request;
    private DataInputStream reply;
    private volatile Future<?> install;
    private Object last;
    private Options settings;
    private Object scene, topic;
    private boolean paused;

    StudioVoice(Path profile) {
        this(KokoroPack.home(profile), Options.read(profile));
    }

    StudioVoice(Path root, Options settings) {
        this.root = root;
        this.settings = settings;
    }

    boolean enabled() { return settings.enabled(); }
    boolean installing() { return install != null && !install.isDone(); }

    static List<String> phrases(String text) {
        String plain = SKIP.matcher(text).replaceAll(" ").replaceAll("\\h+", " ").strip();
        var chunks = new ArrayList<String>();
        int start = 0, count = 0;
        for (int i = 0; i < plain.length();) {
            int cp = plain.codePointAt(i);
            i += Character.charCount(cp);
            count++;
            if (count >= 90 || "。！？!?\n；;".indexOf(cp) >= 0
                    || cp == '.' && (i == plain.length() || Character.isWhitespace(plain.charAt(i)))
                    || count >= 20 && "，, ".indexOf(cp) >= 0 || i == plain.length()) {
                String part = plain.substring(start, i).strip();
                if (part.codePoints().anyMatch(Character::isLetterOrDigit)) chunks.add(part);
                start = i;
                count = 0;
            }
        }
        return chunks;
    }

    void edit(ResearchSession s) {
        var texts = s.language.texts();
        if (installing()) {
            s.message = texts.get("voice.installing");
            return;
        }
        s.edit(texts.get("voice.title"), texts.get("voice.guide") + "\n" + settings.settings(), form -> {
            Options next;
            try {
                next = Options.parse(form);
            } catch (IllegalArgumentException invalid) {
                s.message = texts.get("voice.invalid");
                return;
            }
            stop();
            if (!next.enabled()) {
                save(s, next);
                engine.execute(this::reset);
                return;
            }
            s.message = texts.get("voice.installing");
            install = engine.submit(() -> {
                try {
                    KokoroPack.install(root);
                    start();
                    s.postVoiceUpdate(() -> {
                        if (closed) return;
                        try {
                            save(s, next);
                            if (s.voiceAudible()) speak(s, new Object(), s.language.texts().get("voice.sample"));
                        } catch (IOException e) {
                            s.message = s.language.texts().get("voice.failed");
                        }
                    });
                } catch (Exception invalid) {
                    reset();
                    failure(s);
                }
            });
        });
    }

    private void save(ResearchSession s, Options next) throws IOException {
        ProfileFiles.write(s.profile, "studio", "voice.txt", next.settings().getBytes(UTF_8));
        settings = next;
        s.message = s.language.texts().get(next.enabled() ? "voice.ready" : "voice.disabled");
    }

    private void failure(ResearchSession s) {
        s.postVoiceUpdate(() -> {
            if (closed) return;
            s.message = s.language.texts().get("voice.failed");
        });
    }

    void sync(Object screen, Object currentTopic, boolean audible) {
        if (screen != scene || !java.util.Objects.equals(topic, currentTopic) || !audible && !paused) stop();
        scene = screen;
        topic = currentTopic;
        paused = !audible;
    }

    void stop() { generation.incrementAndGet(); }

    void say(ResearchSession s, Object key, String text, boolean room, boolean research) {
        if (!s.voiceAudible() || !enabled() || room && !settings.room() || research && !settings.research()) return;
        speak(s, key, text);
    }

    private void speak(ResearchSession s, Object key, String text) {
        if (closed || settings.volume() == 0 || key.equals(last) || text.isBlank()) return;
        last = key;
        long epoch = generation.incrementAndGet();
        Options prefs = settings;
        engine.execute(() -> {
            if (expired(epoch)) return;
            try {
                start();
                Future<?> audio = null;
                for (String phrase : phrases(text)) {
                    if (expired(epoch)) break;
                    byte[] pcm = synthesize(phrase, prefs);
                    if (audio != null) audio.get();
                    if (expired(epoch)) break;
                    audio = device.submit(() -> { play(epoch, pcm); return null; });
                }
                if (audio != null) audio.get();
            } catch (Exception failed) {
                reset();
                if (!expired(epoch)) failure(s);
            }
        });
    }

    private boolean expired(long epoch) { return closed || generation.get() != epoch; }

    private void play(long epoch, byte[] bytes) throws Exception {
        if (expired(epoch)) return;
        try (SourceDataLine line = AudioSystem.getSourceDataLine(FORMAT)) {
            line.open(FORMAT, 4800);
            line.start();
            for (int i = 0; i < bytes.length && !expired(epoch);) {
                i += line.write(bytes, i, Math.min(960, bytes.length - i));
            }
            if (expired(epoch)) line.flush();
            else line.drain();
        }
    }

    void start() throws Exception {
        if (worker != null && worker.isAlive()) return;
        KokoroPack.verify(root);
        Path javaHome = Path.of(System.getProperty("java.home"));
        Path code = Path.of(KokoroWorker.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        String cp = String.join(File.pathSeparator, code.toString(), root.resolve(KokoroPack.JVM).toString(),
                root.resolve(KokoroPack.NATIVE).toString());
        String java = File.separatorChar == '\\' ? "javaw.exe" : "java";
        if (closed) throw new IOException("Closed");
        Path scratch = Files.createTempDirectory("laevateinn-speech-").toAbsolutePath();
        ProcessBuilder pb = new ProcessBuilder(javaHome.resolve("bin").resolve(java).toString(),
                "--enable-native-access=ALL-UNNAMED", "-Djava.io.tmpdir=" + scratch,
                "-Duser.home=" + System.getProperty("user.home"), "-cp", cp, KokoroWorker.class.getName())
                .directory(root.resolve(KokoroPack.MODEL).toFile()).redirectError(ProcessBuilder.Redirect.DISCARD);
        for (var key : List.of("OPENAI_API_KEY", "CODEX_API_KEY", "LAEVATEINN_REALTIME_API_KEY",
                "JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS", "CLASSPATH")) pb.environment().remove(key);
        Process child;
        try {
            child = pb.start();
        } catch (IOException | RuntimeException failed) {
            discardWorkerFiles(scratch);
            throw failed;
        }
        cleanup = child.onExit().thenRun(() -> discardWorkerFiles(scratch));
        worker = child;
        if (closed) { reset(); throw new IOException("Closed"); }
        request = new DataOutputStream(worker.getOutputStream());
        reply = new DataInputStream(new BufferedInputStream(worker.getInputStream()));
        var deadline = deadline();
        try {
            if (reply.readInt() != KokoroWorker.RATE) throw new IOException("Voice startup failed");
        } finally {
            deadline.cancel(false);
        }
    }

    private Future<?> deadline() {
        Process current = worker;
        return watchdog.schedule(() -> { current.destroyForcibly(); }, 90, TimeUnit.SECONDS);
    }

    byte[] synthesize(String phrase, Options prefs) throws IOException {
        var deadline = deadline();
        try {
            byte[] text = phrase.getBytes(UTF_8);
            request.writeInt(text.length);
            request.write(text);
            request.writeFloat(prefs.speed() / 100f);
            request.writeFloat(prefs.volume() / 100f);
            request.flush();
            int length = reply.readInt();
            if (length < 0 || length % 2 != 0 || length > 16 * 1024 * 1024) throw new IOException("Invalid waveform");
            byte[] pcm = new byte[length];
            reply.readFully(pcm);
            return pcm;
        } finally {
            deadline.cancel(false);
        }
    }

    private void reset() {
        Process process = worker;
        if (process != null) process.destroyForcibly();
        worker = null;
    }

    @Override public void close() {
        closed = true;
        stop();
        reset();
        engine.shutdownNow();
        device.shutdownNow();
        watchdog.shutdownNow();
        var done = cleanup;
        if (done != null) {
            try {
                done.get(2, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException ignored) {
                // Cleanup also runs after an unusually slow exit.
            }
        }
    }
}
