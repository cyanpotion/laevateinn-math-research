package com.xenoamess.cyan_potion.laevateinn.codex;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.UnaryOperator;

/**
 * One explicitly authorized native conversation. The owning process is never reused.
 * The host owns any capture device and WebRTC peer. This class never opens either.
 */
public final class CodexRealtime implements AutoCloseable {
    public enum Remote {
        UNKNOWN("远控状态未知"), DISABLED("远控已关闭"), CONNECTING("远控连接中"),
        CONNECTED("远控已连接"), ERRORED("远控连接失败");

        private final String caption;
        Remote(String caption) { this.caption = caption; }
        public String caption() { return caption; }

        static Remote read(JsonNode params) {
            return switch (params.path("status").asText("")) {
                case "disabled" -> DISABLED;
                case "connecting" -> CONNECTING;
                case "connected" -> CONNECTED;
                case "errored" -> ERRORED;
                default -> UNKNOWN;
            };
        }
    }

    /** A local voice catalog is not evidence of entitlement to online inference. */
    public record Capabilities(boolean voiceCatalog, Remote remote) {
        public String display() { return display(UnaryOperator.identity()); }
        public String display(UnaryOperator<String> translate) {
            return "Codex " + CodexAppServer.REQUIRED_VERSION + " · "
                    + translate.apply(voiceCatalog ? "已读取实时音色目录" : "实时音色目录不可用") + " · "
                    + translate.apply(remote.caption()) + "\n" + translate.apply("仅检查本机。未验证通话资格，未开启麦克风。");
        }
    }

    /** Retain only the enum. Never retain server names, environment IDs or installation IDs. */
    static final class Control {
        private long sequence;
        private volatile Remote remote = Remote.UNKNOWN;
        Remote status() { return remote; }

        synchronized void observe(long next, JsonNode params) {
            // A notification following the reply can arrive before the requester wakes.
            if (next <= sequence) return;
            sequence = next;
            remote = Remote.read(params);
        }

        Capabilities probe(CodexStdio rpc) throws IOException {
            boolean catalog = false;
            try {
                JsonNode voices = rpc.request("thread/realtime/listVoices", Map.of()).path("voices");
                for (String version : new String[]{"v1", "v2", "v3"}) {
                    var entries = voices.path(version);
                    if (entries.isArray() && entries.valueStream().anyMatch(v -> v.isTextual() && !v.textValue().isBlank()))
                        catalog = true;
                }
            } catch (CodexExchangeException failure) {
                if (failure.reason() != CodexExchangeException.Reason.REJECTED) throw failure;
            }
            try {
                var reply = rpc.requestFrame("remoteControl/status/read", null);
                observe(reply.sequence(), reply.body());
            } catch (CodexExchangeException failure) {
                if (failure.reason() != CodexExchangeException.Reason.REJECTED) throw failure;
            }
            return new Capabilities(catalog, status());
        }
    }

    public enum Version { V1, V2, V3 }
    public enum Transport { WEBSOCKET, WEBRTC, EXISTING_CALL }
    public enum Output { AUDIO, TEXT }

    /** Signalling material is supplied by the authorized peer, never by the model. */
    public record Start(Version version, Transport transport, Output output, String offerOrCallId) {
        public Start {
            Objects.requireNonNull(version);
            Objects.requireNonNull(transport);
            Objects.requireNonNull(output);
            if (output == Output.TEXT && version != Version.V2
                    || transport != Transport.WEBSOCKET && version == Version.V2
                    || (transport == Transport.WEBSOCKET ? offerOrCallId != null
                            : offerOrCallId == null || offerOrCallId.isBlank())) {
                throw new IllegalArgumentException("Unsupported Codex realtime transport");
            }
        }

        Map<String, String> wireTransport() {
            return switch (transport) {
                case WEBSOCKET -> Map.of("type", "websocket");
                case WEBRTC -> Map.of("type", "webrtc", "sdp", offerOrCallId);
                case EXISTING_CALL -> Map.of("type", "existingCall", "callId", offerOrCallId);
            };
        }

        @Override public String toString() { return "Start[" + version + ", " + transport + ", " + output + "]"; }
    }

    public sealed interface Event permits State, Signal, Audio, Sdp, Item { }

    public enum State implements Event {
        STARTING("实时会话启动中"), ACTIVE("实时会话已启动"), STOPPING("实时会话关闭中"),
        CLOSED("实时会话已关闭"), DISCONNECTED("实时会话已断开"), FAILED("实时会话失败"),
        REVOKED("实时会话授权已撤销"), RECOVERY_REQUIRED("实时会话记录需要重新加载");

        private final String caption;
        State(String caption) { this.caption = caption; }
        public String caption() { return caption; }

        boolean terminal() { return this != STARTING && this != ACTIVE && this != STOPPING; }
    }

    public enum Signal implements Event { SPEECH_STARTED, RESPONSE_CANCELLED, HANDOFF_REQUEST, OTHER }
    public enum Role { USER, ASSISTANT }
    public enum Kind { TRANSCRIPT, FRAME, SEGMENT, SESSION_STARTED, SESSION_CLOSED, PROMOTED, INPUT_ACCEPTED, INPUT_SAVED }
    public enum Phase { STARTED, DELTA, COMPLETED }

    /**
     * Flat transcripts have a null item ID. Keep them separate from canonical frames and segments.
     * A completed item's full text replaces its preview. Non-transcript items never expose raw input.
     */
    public record Item(Kind kind, Phase phase, String id, Role role, String text) implements Event {
        @Override public String toString() { return "Item[" + kind + ", " + phase + "]"; }
    }

    public record Sdp(String answer) implements Event {
        @Override public String toString() { return "Sdp[redacted]"; }
    }

    /** Interleaved signed 16-bit little-endian samples. No automatic output device. */
    public record Audio(byte[] pcm, int sampleRate, int channels, String itemId) implements Event {
        public Audio {
            if (sampleRate <= 0 || channels <= 0 || channels > 65535 || pcm == null
                    || pcm.length == 0 || pcm.length % (channels * 2) != 0)
                throw new IllegalArgumentException("Invalid PCM frame");
            pcm = pcm.clone();
        }
        @Override public byte[] pcm() { return pcm.clone(); }
        @Override public String toString() { return "Audio[redacted]"; }
        public int samplesPerChannel() { return pcm.length / (channels * 2); }
    }

    private final CodexStdio rpc;
    private final String thread;
    private final Start start;
    private final BooleanSupplier authorized;
    private final RealtimeItems items = new RealtimeItems();
    private final LinkedBlockingQueue<Event> events = new LinkedBlockingQueue<>(CodexStdio.EVENT_CAPACITY);
    private final Object writes = new Object();
    private volatile State state = State.STARTING;
    private volatile Input input;
    private boolean answered;

    CodexRealtime(CodexStdio rpc, String thread, Start start, BooleanSupplier authorized) {
        this.rpc = rpc;
        this.thread = thread;
        this.start = Objects.requireNonNull(start);
        this.authorized = Objects.requireNonNull(authorized);
    }

    void begin() throws IOException {
        requireGrant();
        rpc.realtime = this;
        request("thread/realtime/start", Map.of("threadId", thread, "transport", start.wireTransport(),
                "version", start.version().name().toLowerCase(java.util.Locale.ROOT),
                "outputModality", start.output() == Output.TEXT ? "text" : "audio",
                "includeStartupContext", false, "clientManagedHandoffs", true));
        // An empty result only acknowledges submission. Wait for thread/realtime/started.
    }

    public State state() { return state; }

    public Remote remoteControlStatus() { return rpc.connected() ? rpc.remote.status() : Remote.UNKNOWN; }

    /** Silence is normal. A timed-out poll never retries input or closes the session. */
    public Event poll(Duration timeout) throws InterruptedException {
        if (state == State.REVOKED) return null;
        if (!granted(authorized)) {
            revoke();
            return State.REVOKED;
        }
        if (state.terminal()) return events.poll();
        Event event = events.poll(timeout.toNanos(), TimeUnit.NANOSECONDS);
        if (state == State.REVOKED || !granted(authorized)) {
            revoke();
            return State.REVOKED;
        }
        return event;
    }

    static boolean granted(BooleanSupplier grant) {
        try {
            return grant.getAsBoolean();
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private void requireGrant() {
        if (!granted(authorized)) {
            revoke();
            throw new IllegalStateException("Realtime grant expired");
        }
    }

    private void requireActive() {
        requireGrant();
        if (state != State.ACTIVE) throw new IllegalStateException("Inactive realtime session");
    }

    public void appendText(String text) throws IOException {
        synchronized (writes) {
            requireActive();
            if (text == null || text.isBlank()) throw new IllegalArgumentException("Empty realtime input");
            request("thread/realtime/appendText", Map.of("threadId", thread, "role", "user", "text", text));
        }
    }

    public void appendSpeech(String text) throws IOException {
        synchronized (writes) {
            requireActive();
            if (start.output() != Output.AUDIO) throw new IllegalStateException("Text output selected");
            if (text == null || text.isBlank()) throw new IllegalArgumentException("Empty speech");
            request("thread/realtime/appendSpeech", Map.of("threadId", thread, "text", text));
        }
    }

    /** Bind a new capture grant on each device change. Late frames from the prior source are refused. */
    public Input bindInput(BooleanSupplier captureGrant) {
        synchronized (writes) {
            requireActive();
            if (start.transport() != Transport.WEBSOCKET) throw new IllegalStateException("Peer owns audio input");
            input = null;
            if (!granted(captureGrant)) throw new IllegalStateException("No audio input grant");
            return input = new Input(captureGrant);
        }
    }

    public final class Input implements AutoCloseable {
        private final BooleanSupplier grant;
        private Input(BooleanSupplier grant) { this.grant = grant; }

        public void appendAudio(byte[] pcm, int sampleRate, int channels) throws IOException {
            synchronized (writes) {
                requireActive();
                if (input != this || !granted(grant)) {
                    close();
                    throw new IllegalStateException("Audio input grant expired");
                }
                var audio = new Audio(pcm, sampleRate, channels, null);
                request("thread/realtime/appendAudio", Map.of("threadId", thread,
                        "audio", Map.of("data", Base64.getEncoder().encodeToString(audio.pcm),
                                "sampleRate", sampleRate, "numChannels", channels,
                                "samplesPerChannel", audio.samplesPerChannel())));
            }
        }

        @Override public void close() {
            synchronized (writes) {
                if (input == this) input = null;
            }
        }
    }

    public void stop() throws IOException {
        synchronized (writes) {
            synchronized (this) {
                if (state.terminal() || state == State.STOPPING) return;
                input = null;
                state = State.STOPPING;
            }
            request("thread/realtime/stop", Map.of("threadId", thread));
        }
    }

    private void request(String method, Map<String, ?> params) throws IOException {
        try {
            if (!rpc.request(method, params).isEmpty()) throw new IOException("Unexpected realtime reply");
        } catch (IOException failure) {
            finish(State.FAILED);
            rpc.close();
            throw failure;
        }
    }

    /** Never wait for a writer or a provider reply when the account grant is withdrawn. */
    public void revoke() {
        synchronized (this) {
            events.clear();
            state = State.REVOKED;
            input = null;
            events.offer(state);
        }
        rpc.close();
    }

    @Override public void close() {
        try {
            stop();
        } catch (IOException ignored) {
            // A failed stop already terminated this dedicated process.
        } finally {
            finish(State.CLOSED);
            rpc.close();
        }
    }

    synchronized void disconnected() { finish(State.DISCONNECTED); }

    private synchronized void finish(State end) {
        if (state.terminal()) return;
        state = end;
        input = null;
        if (!events.offer(end)) {
            events.clear();
            events.offer(end);
        }
    }

    // Reader thread only. No device, caller callback, wait or write is permitted here.
    synchronized boolean observe(String method, JsonNode params) {
        if (!thread.equals(params.path("threadId").textValue())) return false;
        if (state.terminal()) return true;
        try {
            if (method.equals("thread/realtime/closed")) {
                finish(switch (params.path("reason").asText("")) {
                    case "error" -> State.FAILED;
                    case "transport_closed" -> State.DISCONNECTED;
                    case "history_recovery_required" -> State.RECOVERY_REQUIRED;
                    default -> State.CLOSED;
                });
            } else if (method.equals("thread/realtime/error")
                    || method.equals("error") && !params.path("willRetry").asBoolean(false)) {
                finish(State.FAILED);
            } else if (method.equals("thread/closed") || method.equals("thread/deleted")) {
                finish(State.DISCONNECTED);
            } else if (method.equals("thread/realtime/started") && state == State.STARTING) {
                if (!start.version().name().toLowerCase(java.util.Locale.ROOT).equals(params.path("version").textValue()))
                    throw new IllegalArgumentException();
                items.started(params);
                emit(state = State.ACTIVE);
            } else if ((method.equals("thread/realtime/item/started") || method.equals("thread/realtime/item/completed"))
                    && (state == State.STOPPING || state == State.STARTING
                    && "realtimeSessionStarted".equals(params.at("/item/type").textValue()))) {
                // 0.180.0 publishes the session-start pair before "started" and seals items during stop.
                emit(items.event(method, params));
            } else if (state == State.ACTIVE) {
                switch (method) {
                    case "thread/realtime/sdp" -> {
                        if (start.transport() == Transport.WEBRTC && !answered) {
                            emit(new Sdp(RealtimeItems.required(params, "sdp")));
                            answered = true;
                        }
                    }
                    case "thread/realtime/outputAudio/delta" -> {
                        if (start.output() == Output.AUDIO && start.transport() == Transport.WEBSOCKET)
                            emit(RealtimeItems.audio(params.path("audio")));
                    }
                    default -> emit(items.event(method, params));
                }
            }
        } catch (IllegalArgumentException malformed) {
            finish(State.FAILED);
            Thread.startVirtualThread(rpc::close);
        }
        // No ordinary turn can run on this process. Never enqueue native handoff traffic as a game turn.
        return true;
    }

    private void emit(Event event) {
        if (event != null && !events.offer(event)) throw new IllegalArgumentException();
    }
}
