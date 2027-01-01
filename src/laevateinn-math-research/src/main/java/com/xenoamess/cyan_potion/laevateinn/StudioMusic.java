package com.xenoamess.cyan_potion.laevateinn;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.SourceDataLine;
import javax.sound.sampled.UnsupportedAudioFileException;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.TimeUnit;

/** Single local music voice. All asset and device I/O stays on a daemon thread. */
final class StudioMusic implements AutoCloseable {
    @FunctionalInterface interface Assets { AudioInputStream open(String path) throws IOException; }
    @FunctionalInterface interface Device { SourceDataLine line(AudioFormat format) throws LineUnavailableException; }

    private record Cue(String id) {}
    private record Request(String scene, int volume, Cue cue) {}
    private static final Request OFF = new Request("off", 0, null);

    /** One reading owns one performance. The game thread retires its skip button. */
    static final class StoryCue {
        private final Cue cue;
        private boolean finished;

        private StoryCue(Cue cue) { this.cue = cue; }
        static StoryCue theme() { return new StoryCue(new Cue("theme")); }
        boolean finished() { return finished; }
    }

    static final StoryCue STORY_QUIET = new StoryCue(new Cue("quiet"));
    private static final int FRAME = 4; // signed, little-endian, 16-bit stereo
    private final Assets files;
    private final Device device;
    private final long restNanos;
    private volatile Request requested = OFF;
    private volatile boolean closed;
    private boolean started;
    private StoryCue story;

    StudioMusic() {
        this(StudioMusic::open, AudioSystem::getSourceDataLine, 6_000);
    }

    static AudioInputStream open(String path) throws IOException {
        InputStream input = StudioMusic.class.getResourceAsStream(path);
        if (input == null) throw new IOException("Missing score " + path);
        return path.endsWith(".ogg") ? StudioVorbis.open(input) : wav(input);
    }

    static AudioInputStream wav(InputStream input) throws IOException {
        var stream = new BufferedInputStream(input);
        try {
            return AudioSystem.getAudioInputStream(stream);
        } catch (UnsupportedAudioFileException | IOException | RuntimeException invalid) {
            stream.close();
            throw new IOException("无法读取本地配乐。", invalid);
        }
    }

    StudioMusic(Assets files, Device device, long restMillis) {
        this.files = files;
        this.device = device;
        restNanos = TimeUnit.MILLISECONDS.toNanos(Math.clamp(restMillis, 1, 600_000));
    }

    /** Repeated renders of the same scene never restart playback. Off also cancels event music. */
    synchronized void scene(String id, int volume) {
        if (closed) return;
        if (volume <= 0 || !("study".equals(id) || "focus".equals(id) || "question".equals(id))) {
            if (requested == OFF) return;
            requested = OFF;
        } else {
            volume = Math.min(100, volume);
            if (id.equals(requested.scene) && requested.volume == volume) return;
            requested = new Request(id, volume, requested.cue);
            if (!started) {
                started = true;
                Thread.ofPlatform().name("Laevateinn music").daemon().start(new Player());
            }
        }
        notifyAll();
    }

    /** Keep only the latest event. A reveal may replace a draw, never queue behind it. */
    synchronized void cue(String id) {
        if (closed || requested == OFF || !("theme".equals(id) || "draw".equals(id) || "gold".equals(id))) return;
        requested = new Request(requested.scene, requested.volume, new Cue(id));
        notifyAll();
    }

    /** Called even while muted. A missed or completed performance never starts on a later frame. */
    synchronized boolean story(StoryCue next) {
        Cue cue = requested.cue;
        if (story != next) {
            if (story != null && cue == story.cue) cue = null;
            if (story != null && story != STORY_QUIET) story.finished = true;
            story = next;
            if (next != null && !next.finished) cue = next.cue;
        }
        // Returning from the tray during the final dialogue should still hold the backing track.
        if (next == STORY_QUIET && cue == null) cue = next.cue;
        if (requested != OFF && cue != requested.cue) {
            requested = new Request(requested.scene, requested.volume, cue);
            notifyAll();
        }
        if (next == null || next == STORY_QUIET || next.finished || requested.cue == next.cue) return false;
        next.finished = true;
        return true;
    }

    /** A scene transition can silence the tower without cancelling an unrelated cue. */
    synchronized void tower(boolean audible, boolean strike) {
        if (closed || requested == OFF) return;
        if (audible && strike && requested.cue == null && "study".equals(requested.scene)) {
            requested = new Request(requested.scene, requested.volume, new Cue("bells"));
        } else if (!audible && requested.cue != null && "bells".equals(requested.cue.id)) {
            requested = new Request(requested.scene, requested.volume, null);
        } else return;
        notifyAll();
    }

    @Override public synchronized void close() {
        closed = true;
        requested = OFF;
        notifyAll();
    }

    private synchronized void consumed(Cue cue) {
        if (requested.cue == cue) requested = new Request(requested.scene, requested.volume, null);
    }

    private synchronized void idle(Request state, long nanos) throws InterruptedException {
        if (closed || state != requested) return;
        if (nanos == 0) wait();
        else if (nanos > 0) TimeUnit.NANOSECONDS.timedWait(this, nanos);
    }

    private final class Player implements Runnable {
        private SourceDataLine line;
        // Park each programme at its current decoder position while another screen is shown.
        private final Programme room = new Programme("study", "office.ogg", "morning.ogg", "shelf.ogg", "tea.ogg");
        private final Programme desk = new Programme("focus", "reading.ogg", "margin.ogg", "proof.ogg", "lamp.ogg");
        private final Programme intro = new Programme("question", "question.wav");
        private Programme active;
        private Track event;
        private long stalledSince;

        private final class Programme {
            final String scene;
            final String[] files;
            int next;
            Track current;
            long quietUntil;
            boolean finished;

            Programme(String scene, String... files) {
                this.scene = scene;
                this.files = files;
            }

            void complete() {
                current = discard(current);
                next = (next + 1) % files.length;
                if (this == intro) finished = true;
                else quietUntil = System.nanoTime() + restNanos;
            }
        }

        @Override public void run() {
            try {
                while (!closed) {
                    Request state = requested;
                    try {
                        tick(state);
                    } catch (LineUnavailableException | IOException | RuntimeException | LinkageError unavailable) {
                        // No UI errors or repeated device probes on every frame. A later scene can retry.
                        release(false);
                        event = discard(event);
                        if (active != null) active.current = discard(active.current);
                        if (state.cue != null) consumed(state.cue);
                        else idle(state, TimeUnit.SECONDS.toNanos(30));
                    }
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } finally {
                discard(event);
                discard(room.current);
                discard(desk.current);
                discard(intro.current);
                release(false);
            }
        }

        private void tick(Request state) throws IOException, LineUnavailableException, InterruptedException {
            Track playing = event != null ? event : active == null ? null : active.current;
            if (playing != null && playing.gain > 0 && !playing.wanted(state)) {
                play(playing, 0, state);
                return;
            }
            if (event != null && event.cue != state.cue) event = discard(event);
            if (state == OFF || state.cue == STORY_QUIET.cue) {
                release(true);
                idle(state, 0);
                return;
            }
            if (active == intro && !"question".equals(state.scene)) {
                intro.current = discard(intro.current);
                intro.finished = false;
            }
            active = switch (state.scene) {
                case "question" -> intro;
                case "focus" -> desk;
                default -> room;
            };
            if (state.cue != null) {
                if (event == null) {
                    try {
                        event = new Track(state.cue.id, state.cue.id + ".wav", state.cue);
                    } catch (IOException | RuntimeException missingCue) {
                        consumed(state.cue);
                        return;
                    }
                }
                play(event, state.volume, state);
            } else if (active.finished || active.quietUntil - System.nanoTime() > 0) {
                release(true);
                idle(state, active.finished ? 0 : Math.max(1, active.quietUntil - System.nanoTime()));
            } else {
                if (active.current == null) {
                    active.current = new Track(active.scene, active.files[active.next], null);
                }
                play(active.current, state.volume, state);
            }
        }

        private void play(Track track, int volume, Request state)
                throws IOException, LineUnavailableException, InterruptedException {
            AudioFormat format = track.audio.getFormat();
            if (line != null && !line.getFormat().matches(format)) release(true);
            if (closed || requested != state) return;
            if (line == null) {
                // If the output disappeared during a fade, there is nothing left to fade out.
                if (volume == 0) {
                    track.gain = 0;
                    return;
                }
                line = device.line(format);
                if (startupCancelled()) return;
                line.open(format, track.buffer.length * 6);
                if (startupCancelled()) return;
                line.start();
            }
            // Avoid a blocking write to a full or disconnected device.
            int available = line.available() / FRAME;
            if (available <= 0) {
                if (stalledSince == 0) stalledSince = System.nanoTime();
                if (System.nanoTime() - stalledSince > TimeUnit.SECONDS.toNanos(2)) throw new IOException();
                idle(state, TimeUnit.MILLISECONDS.toNanos(5));
                return;
            }
            stalledSince = 0;
            if (closed || requested != state) return;
            int bytes = track.read(available, volume);
            if (line.write(track.buffer, 0, bytes) != bytes) throw new IOException();
            if (track.remaining > 0) return;
            if (track == event) {
                consumed(track.cue);
                event = discard(track);
            } else {
                active.complete();
            }
        }

        // Lookup and open can both block across a mute or a trip to the tray.
        private boolean startupCancelled() {
            if (closed) return true;
            if (requested != OFF) return false;
            release(false);
            return true;
        }

        private void release(boolean tail) {
            SourceDataLine output = line;
            line = null;
            stalledSince = 0;
            if (output == null) return;
            try {
                // drain() can wait forever after a device disappears.
                long until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(120);
                while (tail && !closed && until - System.nanoTime() > 0
                        && output.available() < output.getBufferSize()) Thread.sleep(3);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } catch (RuntimeException | LinkageError ignored) {
                // Still release the line if the mixer vanished.
            } finally {
                try { output.close(); } catch (RuntimeException | LinkageError ignored) { }
            }
        }
    }

    private static Track discard(Track track) {
        if (track != null) {
            try { track.audio.close(); } catch (IOException | RuntimeException ignored) { }
        }
        return null;
    }

    private final class Track {
        final String id;
        final Cue cue;
        final AudioInputStream audio;
        final byte[] buffer;
        final double step;
        long remaining;
        double gain;

        Track(String id, String filename, Cue cue) throws IOException {
            this.id = id;
            this.cue = cue;
            audio = files.open("/laevateinn/music/" + filename);
            var format = audio.getFormat();
            int rate = Math.round(format.getSampleRate());
            remaining = audio.getFrameLength();
            if (rate < 8_000 || rate > 192_000 || !format.getEncoding().equals(AudioFormat.Encoding.PCM_SIGNED)
                    || format.getSampleSizeInBits() != 16 || format.getChannels() != 2 || format.isBigEndian()
                    || format.getFrameSize() != FRAME || remaining <= 0) {
                audio.close();
                throw new IOException("无法读取本地配乐 " + filename);
            }
            buffer = new byte[FRAME * (rate / 100)];
            step = 1.0 / Math.max(1, Math.min(remaining / 4, rate / 8));
        }

        boolean wanted(Request state) {
            return state.cue == cue && (cue != null || id.equals(state.scene));
        }

        int read(int available, int volume) throws IOException {
            int n = audio.read(buffer, 0, Math.min(available, buffer.length / FRAME) * FRAME);
            if (n <= 0 || n % FRAME != 0) throw new IOException();
            for (int i = 0; i < n; i += FRAME) {
                double target = Math.min(volume / 100.0, --remaining * step);
                gain = Math.clamp(target, gain - step, gain + step);
                for (int j = i; j < i + FRAME; j += 2) {
                    int sample = (buffer[j] & 255) | buffer[j + 1] << 8;
                    int scaled = (int) Math.round(sample * gain);
                    buffer[j] = (byte) scaled;
                    buffer[j + 1] = (byte) (scaled >> 8);
                }
            }
            return n;
        }
    }
}
