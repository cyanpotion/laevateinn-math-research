package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.RealtimeAccount;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexNetwork;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexRealtime;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexRealtime.Audio;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexRealtime.Event;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexRealtime.Item;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexRealtime.Kind;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexRealtime.Phase;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexRealtime.Role;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexRealtime.Signal;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/** A single dialog owns its private volatile captions, capture grants and isolated Codex processes. */
final class StudioRealtime implements RealtimeClient {
    enum State {
        IDLE, SCANNING, STARTING, ACTIVE, PAUSED, STOPPING, CLOSED, DISCONNECTED, FAILED, REVOKED,
        NO_INPUT, NO_OUTPUT, INPUT_ERROR, OUTPUT_ERROR, UNSUPPORTED, ACCOUNT_REQUIRED, CODEX_REQUIRED
    }

    record Caption(boolean user, String text, boolean complete) {
        @Override public String toString() { return "Realtime caption"; }
    }
    record View(State state, List<String> inputs, List<String> outputs, int input, int output,
                List<Caption> captions, long revision) {
        @Override public String toString() { return "Realtime view " + state; }
    }

    interface Host {
        boolean desktop();
        Grant approve(RealtimeAccount account) throws IOException;
    }
    interface Grant {
        boolean current();
        Channel open(BooleanSupplier live) throws IOException, InterruptedException;
    }
    interface Channel {
        Event poll(Duration wait) throws InterruptedException;
        Sender bind(BooleanSupplier active);
        void end(boolean revoke);
    }
    interface Sender {
        void send(byte[] pcm) throws IOException;
    }

    private record Native(CodexRealtime session) implements Channel {
        @Override public Event poll(Duration wait) throws InterruptedException { return session.poll(wait); }
        @Override public Sender bind(BooleanSupplier active) {
            var input = session.bindInput(active);
            return pcm -> input.appendAudio(pcm, RealtimeAudioDevices.RATE, 1);
        }
        @Override public void end(boolean revoke) {
            if (revoke) session.revoke();
            else session.close();
        }
    }

    private static final class MissingCodex extends IOException {
        private static final long serialVersionUID = 1L;
    }

    private static Host desktop(ResearchSession room) {
        return new Host() {
            @Override public boolean desktop() { return room.realtimeDesktop(); }
            @Override public Grant approve(RealtimeAccount account) throws IOException {
                if (account == null || !account.current()) throw new IOException();
                String route;
                CodexNetwork network;
                synchronized (room.network) {
                    route = room.network.setting();
                    network = CodexNetwork.snapshot(room.network);
                }
                boolean english = room.language.english();
                return new Grant() {
                    @Override public boolean current() {
                        return desktop() && !room.network.damaged()
                                && route.equals(room.network.setting());
                    }
                    @Override public Channel open(BooleanSupplier live) throws IOException, InterruptedException {
                        java.nio.file.Path executable;
                        try {
                            executable = room.codex.verified();
                        } catch (IOException missing) {
                            throw new MissingCodex();
                        }
                        return new Native(account.open(executable, room.profile, network, english, live));
                    }
                };
            }
        };
    }

    private final RealtimeAudioDevices devices;
    private final Host host;
    private final List<Caption> captions = new ArrayList<>();
    private RealtimeAudioDevices.Inventory inventory = new RealtimeAudioDevices.Inventory(List.of(), List.of());
    private int input = -1, output = -1;
    private State state = State.IDLE;
    private volatile long revision;
    private View view;
    private long scan;
    private volatile boolean closed;
    private boolean reconnectable;
    private Call call;

    StudioRealtime(ResearchSession room) { this(desktop(room), new JavaSoundRealtime()); }

    StudioRealtime(Host host, RealtimeAudioDevices devices) {
        this.host = host;
        this.devices = devices;
    }

    @Override public long revision() { return revision; }

    @Override public synchronized View view() {
        if (view == null || view.revision() != revision) {
            view = new View(state, inventory.inputs().stream().map(RealtimeAudioDevices.Device::name).toList(),
                    inventory.outputs().stream().map(RealtimeAudioDevices.Device::name).toList(),
                    input, output, List.copyOf(captions), revision);
        }
        return view;
    }

    private void changed(State next) {
        state = next;
        view = null;
        revision++;
    }

    @Override public synchronized void refreshDevices() {
        if (!configurable()) return;
        if (!host.desktop()) {
            changed(State.UNSUPPORTED);
            return;
        }
        long ticket = ++scan;
        changed(State.SCANNING);
        Thread.startVirtualThread(() -> {
            RealtimeAudioDevices.Inventory found;
            try {
                found = devices.scan();
            } catch (RuntimeException | LinkageError unavailable) {
                found = null;
            }
            synchronized (this) {
                if (ticket != scan || closed) return;
                var next = found == null ? new RealtimeAudioDevices.Inventory(List.of(), List.of()) : found;
                input = selection(inventory.inputs(), input, next.inputs());
                output = selection(inventory.outputs(), output, next.outputs());
                inventory = next;
                if (call != null) changed(State.PAUSED);
                else if (found == null) changed(State.UNSUPPORTED);
                else if (input < 0) changed(State.NO_INPUT);
                else if (output < 0) changed(State.NO_OUTPUT);
                else changed(reconnectable ? State.DISCONNECTED : State.IDLE);
            }
        });
    }

    private static int selection(List<RealtimeAudioDevices.Device> old, int index,
                                 List<RealtimeAudioDevices.Device> next) {
        if (next.isEmpty()) return -1;
        if (index < 0) return 0;
        // A removed microphone must not transfer consent to another endpoint.
        return next.indexOf(old.get(index));
    }

    private boolean configurable() {
        return !closed && state != State.SCANNING && (call == null || state == State.PAUSED);
    }

    @Override public synchronized void selectInput(int index) {
        if (!configurable() || index < 0 || index >= inventory.inputs().size()) return;
        input = index;
        selectionChanged();
    }

    @Override public synchronized void selectOutput(int index) {
        if (!configurable() || index < 0 || index >= inventory.outputs().size()) return;
        output = index;
        selectionChanged();
    }

    private void selectionChanged() {
        if (call != null) changed(State.PAUSED);
        else if (input < 0) changed(State.NO_INPUT);
        else if (output < 0) changed(State.NO_OUTPUT);
        else changed(reconnectable ? State.DISCONNECTED : State.IDLE);
    }

    @Override public synchronized void start(RealtimeAccount account) { begin(account, false); }
    @Override public synchronized void reconnect(RealtimeAccount account) { begin(account, true); }

    private void begin(RealtimeAccount account, boolean reconnect) {
        try {
            if (!closed && call == null && state != State.SCANNING) launch(account, reconnect);
        } finally {
            if (account != null && (call == null || call.account != account)) account.close();
        }
    }

    private void launch(RealtimeAccount account, boolean reconnect) {
        if (!host.desktop()) { changed(State.UNSUPPORTED); return; }
        if (input < 0) { changed(State.NO_INPUT); return; }
        if (output < 0) { changed(State.NO_OUTPUT); return; }
        if (reconnect && !reconnectable) {
            captions.clear();
            changed(State.REVOKED);
            return;
        }
        if (!reconnect) captions.clear();
        Grant approved;
        try {
            // Check the original confirmation snapshot before scheduling any I/O.
            approved = host.approve(account);
        } catch (IOException | RuntimeException missing) {
            reconnectable = false;
            captions.clear();
            changed(State.ACCOUNT_REQUIRED);
            return;
        }
        if (!approved.current()) {
            reconnectable = false;
            captions.clear();
            changed(State.REVOKED);
            return;
        }
        changed(State.STARTING);
        call = new Call(approved, account);
        call.worker.start();
    }

    @Override public synchronized void pause() {
        if (call == null || state != State.ACTIVE) return;
        call.paused = true;
        call.epoch++;
        changed(State.PAUSED);
    }

    @Override public synchronized void resume() {
        if (closed || call == null || state != State.PAUSED || input < 0 || output < 0) return;
        call.paused = false;
        changed(State.STARTING);
    }

    @Override public synchronized void stop() {
        if (closed) return;
        scan++;
        reconnectable = false;
        if (call == null) changed(State.CLOSED);
        else call.finish(State.CLOSED);
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        scan++;
        reconnectable = false;
        captions.clear();
        if (call != null) {
            call.finish(State.CLOSED);
            // An outstanding appendAudio can hold the bind/stop lock. Revoke without that lock.
            if (call.channel != null) Thread.startVirtualThread(call::revoke);
        }
        changed(State.CLOSED);
    }

    // Capture and playback own separate workers. The event loop never blocks on a device read
    // or on network acknowledgement of an input frame.
    private final class Call implements Runnable {
        final Thread worker = Thread.ofVirtual().unstarted(this);
        final Grant grant;
        final RealtimeAccount account;
        final Map<Object, Integer> pending = new HashMap<>();
        final AtomicBoolean revoking = new AtomicBoolean();
        volatile boolean paused;
        volatile long epoch;
        volatile State end;
        volatile Channel channel;
        Media media;
        boolean started;
        final Map<Role, Boolean> canonical = new EnumMap<>(Role.class);

        Call(Grant grant, RealtimeAccount account) {
            this.grant = grant;
            this.account = account;
        }

        boolean authorized() {
            try { return grant.current(); }
            catch (RuntimeException unavailable) { return false; }
        }

        boolean live() { return !closed && end == null && authorized(); }

        // A player stop immediately withdraws the capture grant. Retain just enough authority
        // to close the existing session gracefully. Exiting the page revokes both grants.
        boolean connection() {
            return !closed && (end == null || end == State.CLOSED && channel != null) && authorized();
        }

        void revoke() {
            if (revoking.compareAndSet(false, true)) channel.end(true);
        }

        void finish(State reason) {
            synchronized (StudioRealtime.this) {
                if (call != this || end != null) return;
                end = reason;
                scan++;
                if (!closed) changed(State.STOPPING);
                if (channel == null && worker != Thread.currentThread()) worker.interrupt();
            }
        }

        @Override public void run() {
            try {
                try (account) {
                    if (!live()) return;
                    channel = grant.open(this::connection);
                }
                while (live()) {
                    if (media != null && !media.current()) {
                        media.close();
                        media = null;
                    }
                    if (started && !paused && media == null) {
                        synchronized (StudioRealtime.this) {
                            if (paused || closed || end != null) continue;
                            media = new Media(epoch, inventory.inputs().get(input), inventory.outputs().get(output));
                        }
                        media.open();
                        if (!media.current()) continue;
                        synchronized (StudioRealtime.this) {
                            if (media.current()) changed(State.ACTIVE);
                        }
                    }
                    Event event = channel.poll(Duration.ofMillis(50));
                    if (event instanceof CodexRealtime.State status) {
                        switch (status) {
                            case ACTIVE -> started = true;
                            case REVOKED -> finish(State.REVOKED);
                            case DISCONNECTED -> finish(State.DISCONNECTED);
                            case CLOSED -> finish(State.CLOSED);
                            case FAILED, RECOVERY_REQUIRED -> finish(State.FAILED);
                            default -> { }
                        }
                    } else if (event instanceof Item item) subtitle(item);
                    else if (media != null && media.current()) {
                        if (event instanceof Audio chunk) media.enqueue(chunk);
                        else if (event == Signal.SPEECH_STARTED || event == Signal.RESPONSE_CANCELLED) media.flush();
                    }
                }
            } catch (MissingCodex missing) {
                finish(State.CODEX_REQUIRED);
            } catch (IOException | RuntimeException | InterruptedException | LinkageError failed) {
                finish(State.FAILED);
            } finally {
                if (media != null) media.close();
                boolean revoked = !authorized() || end == State.REVOKED;
                try {
                    if (channel != null) {
                        if (closed || revoked || end != State.CLOSED) revoke();
                        else channel.end(false);
                    }
                } finally {
                    synchronized (StudioRealtime.this) {
                        if (call == this) {
                            call = null;
                            scan++;
                            if (revoked || closed) captions.clear();
                            reconnectable = !revoked && !closed && end != State.CLOSED && end != State.CODEX_REQUIRED;
                            changed(closed ? State.CLOSED : revoked ? State.REVOKED : end == null ? State.FAILED : end);
                        }
                    }
                }
            }
        }

        private void subtitle(Item item) {
            if (item.role() == null || item.text() == null) return;
            boolean keyed = item.kind() == Kind.FRAME || item.kind() == Kind.SEGMENT;
            if (!keyed && item.kind() != Kind.TRANSCRIPT) return;
            // Input and output may use different representations. Deduplicate per speaker.
            if (canonical.computeIfAbsent(item.role(), ignored -> keyed) != keyed) return;
            Object key = keyed ? item.id() : item.role();
            synchronized (StudioRealtime.this) {
                if (closed || end != null || call != this) return;
                int index = pending.computeIfAbsent(key, ignored -> {
                    captions.add(new Caption(item.role() == Role.USER, "", false));
                    return captions.size() - 1;
                });
                boolean complete = item.phase() == Phase.COMPLETED;
                String text = item.phase() == Phase.DELTA ? captions.get(index).text() + item.text() : item.text();
                captions.set(index, new Caption(item.role() == Role.USER, text, complete));
                if (complete) pending.remove(key);
                revision++;
            }
        }

        private final class Media {
            final long generation;
            final RealtimeAudioDevices.Device microphone, speaker;
            final ArrayBlockingQueue<Audio> pendingAudio = new ArrayBlockingQueue<>(1);
            RealtimeAudioDevices.Playback outputLine;
            RealtimeAudioDevices.Capture inputLine;
            Thread playback;
            volatile boolean released;

            Media(long generation, RealtimeAudioDevices.Device microphone, RealtimeAudioDevices.Device speaker) {
                this.generation = generation;
                this.microphone = microphone;
                this.speaker = speaker;
            }

            boolean current() { return !released && epoch == generation && !paused && live(); }

            void open() {
                State issue = State.DISCONNECTED;
                try {
                    if (!current()) return;
                    Sender sender = channel.bind(this::current);
                    if (!current()) return;
                    issue = State.OUTPUT_ERROR;
                    outputLine = devices.speaker(speaker);
                    if (!current()) return;
                    issue = State.INPUT_ERROR;
                    inputLine = devices.microphone(microphone);
                    if (!current()) return;
                    playback = Thread.startVirtualThread(this::play);
                    Thread.startVirtualThread(() -> record(sender));
                } catch (IOException | RuntimeException | LinkageError failure) {
                    if (current()) finish(issue);
                }
            }

            void record(Sender sender) {
                while (current()) {
                    byte[] chunk;
                    try {
                        chunk = inputLine.read();
                        if (chunk == null || chunk.length == 0) throw new IOException();
                    } catch (IOException | RuntimeException failed) {
                        if (current()) finish(State.INPUT_ERROR);
                        break;
                    }
                    if (!current()) break;
                    try {
                        sender.send(chunk);
                    } catch (IOException | RuntimeException failed) {
                        if (current()) finish(State.DISCONNECTED);
                        break;
                    }
                }
            }

            void enqueue(Audio chunk) throws InterruptedException {
                while (current() && !pendingAudio.offer(chunk, 50, TimeUnit.MILLISECONDS)) {
                    // Keep checking pause and consent even if the output driver stops accepting samples.
                }
            }

            void play() {
                try {
                    while (current()) {
                        Audio chunk = pendingAudio.take();
                        if (current()) outputLine.play(chunk);
                    }
                } catch (InterruptedException | IOException | RuntimeException failure) {
                    if (current()) finish(State.OUTPUT_ERROR);
                }
            }

            void flush() {
                pendingAudio.clear();
                try {
                    outputLine.flush();
                } catch (RuntimeException unavailable) {
                    if (current()) finish(State.OUTPUT_ERROR);
                }
            }

            void close() {
                released = true;
                pendingAudio.clear();
                if (playback != null) playback.interrupt();
                // Closing the line unblocks a native read. An interrupt during appendAudio would
                // close Codex's pipe and break pause/resume, so leave the in-flight RPC alone.
                try { if (inputLine != null) inputLine.close(); } catch (RuntimeException ignored) { }
                try { if (outputLine != null) outputLine.close(); } catch (RuntimeException ignored) { }
            }
        }
    }
}
