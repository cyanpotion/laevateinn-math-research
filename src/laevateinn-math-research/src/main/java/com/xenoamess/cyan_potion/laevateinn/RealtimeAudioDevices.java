package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.codex.CodexRealtime.Audio;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.Mixer;
import javax.sound.sampled.SourceDataLine;
import javax.sound.sampled.TargetDataLine;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Session-owned Java Sound lines. Enumerating mixers never opens a line. */
interface RealtimeAudioDevices {
    int RATE = 24_000;
    record Device(String name, Mixer.Info mixer) {
        @Override public String toString() { return "Realtime device"; }
    }
    record Inventory(List<Device> inputs, List<Device> outputs) {
        public Inventory { inputs = List.copyOf(inputs); outputs = List.copyOf(outputs); }
    }

    interface Capture extends AutoCloseable {
        byte[] read() throws IOException;
        @Override void close();
    }

    interface Playback extends AutoCloseable {
        void play(Audio audio) throws IOException;
        void flush();
        @Override void close();
    }

    Inventory scan();
    Capture microphone(Device device) throws IOException;
    Playback speaker(Device device) throws IOException;
}

final class JavaSoundRealtime implements RealtimeAudioDevices {
    // Prefer native PCM. Some USB/Bluetooth endpoints only expose their physical mixer format.
    private static final List<AudioFormat> FORMATS = List.of(format(RATE, 1), format(48000, 1),
            format(44100, 1), format(RATE, 2), format(48000, 2), format(44100, 2),
            format(16000, 1), format(8000, 1));

    private static AudioFormat format(int rate, int channels) {
        return new AudioFormat(rate, 16, channels, true, false);
    }

    @Override public Inventory scan() {
        var inputs = new ArrayList<Device>();
        var outputs = new ArrayList<Device>();
        for (var info : AudioSystem.getMixerInfo()) {
            try {
                var mixer = AudioSystem.getMixer(info);
                var device = new Device(info.getName().replaceAll("\\p{Cntrl}", " ").strip(), info);
                if (supports(mixer, TargetDataLine.class)) inputs.add(device);
                if (supports(mixer, SourceDataLine.class)) outputs.add(device);
            } catch (IllegalArgumentException | SecurityException unavailable) {
                // Hot unplug during enumeration must not disable other endpoints.
            }
        }
        return new Inventory(inputs, outputs);
    }

    private static boolean supports(Mixer mixer, Class<? extends DataLine> type) {
        return FORMATS.stream().anyMatch(f -> mixer.isLineSupported(new DataLine.Info(type, f)));
    }

    private static <T extends DataLine> T open(Device device, Class<T> type) throws IOException {
        // Never let a disconnected selection silently fall back to the system default.
        Mixer mixer = AudioSystem.getMixer(java.util.Objects.requireNonNull(device.mixer()));
        for (AudioFormat format : FORMATS) {
            var info = new DataLine.Info(type, format);
            if (!mixer.isLineSupported(info)) continue;
            T line = null;
            try {
                line = type.cast(mixer.getLine(info));
                int buffer = (int) format.getSampleRate() * format.getFrameSize() / 10;
                if (line instanceof TargetDataLine target) target.open(format, buffer);
                else ((SourceDataLine) line).open(format, buffer);
                line.start();
                return line;
            } catch (LineUnavailableException | IllegalArgumentException refused) {
                if (line != null) line.close();
            } catch (RuntimeException failed) {
                if (line != null) line.close();
                throw failed;
            }
        }
        throw new IOException("Audio endpoint unavailable");
    }

    private static void release(DataLine line) {
        // A concurrent read or write may be blocked. Do not drain stale audio on withdrawal.
        try {
            line.stop();
            line.flush();
        } finally {
            line.close();
        }
    }

    @Override public Capture microphone(Device device) throws IOException {
        var line = open(device, TargetDataLine.class);
        return new Capture() {
            final AudioFormat format = line.getFormat();
            final int rate = (int) format.getSampleRate();
            final byte[] chunk = new byte[rate / 50 * format.getFrameSize()]; // 20 ms
            final Pcm converter = new Pcm(RATE, 1);
            @Override public byte[] read() throws IOException {
                int count = line.read(chunk, 0, chunk.length);
                if (count != chunk.length || !line.isOpen()) throw new IOException("Capture ended");
                return converter.convert(chunk, rate, format.getChannels());
            }
            @Override public void close() { release(line); }
        };
    }

    @Override public Playback speaker(Device device) throws IOException {
        var line = open(device, SourceDataLine.class);
        return new Playback() {
            final AudioFormat format = line.getFormat();
            final Pcm converter = new Pcm((int) format.getSampleRate(), format.getChannels());
            volatile long flushes;
            @Override public void play(Audio audio) throws IOException {
                long generation = flushes;
                byte[] pcm = audio.pcm();
                // Keep both memory and time spent in one native write bounded when the server
                // sends a long response as one chunk, including at unusual source rates.
                long block = Math.max(1, audio.sampleRate() / 50) * 2L * audio.channels();
                for (int at = 0; at < pcm.length && generation == flushes;) {
                    int end = (int) Math.min(pcm.length, at + block);
                    byte[] part = at == 0 && end == pcm.length ? pcm : Arrays.copyOfRange(pcm, at, end);
                    byte[] data = converter.convert(part, audio.sampleRate(), audio.channels());
                    if (generation != flushes) return;
                    int count = line.write(data, 0, data.length);
                    if (generation == flushes && (count != data.length || !line.isOpen()))
                        throw new IOException("Playback ended");
                    at = end;
                }
            }
            @Override public void flush() { flushes++; line.flush(); }
            @Override public void close() { release(line); }
        };
    }

    /** Signed PCM16 LE with per-stream fractional phase across chunk boundaries. */
    static final class Pcm {
        private final int rate, channels;
        private int sourceRate, sourceChannels, last;
        private long phase, sum;

        Pcm(int rate, int channels) {
            this.rate = rate;
            this.channels = channels;
        }

        byte[] convert(byte[] pcm, int from, int tracks) throws IOException {
            if (from <= 0 || tracks <= 0 || tracks > 65535 || pcm.length == 0 || pcm.length % (tracks * 2) != 0)
                throw new IOException("Invalid PCM");
            if (from != sourceRate || tracks != sourceChannels) {
                sourceRate = from;
                sourceChannels = tracks;
                phase = sum = 0;
                last = mono(pcm, 0, tracks);
            }
            if (from == rate && tracks == channels) return pcm;
            long frames = pcm.length / (2L * tracks);
            long count = rate < from ? (frames * rate + phase) / from : Math.ceilDiv(frames * rate - phase, from);
            byte[] result = new byte[Math.toIntExact(count * channels * 2)];
            int out = 0;
            for (int at = 0; at < pcm.length; at += tracks * 2) {
                int value = mono(pcm, at, tracks);
                if (rate < from) {
                    // Integrate each sample over its share of a destination frame. Carry the
                    // unused fraction across reads, including 44.1 kHz to 24 kHz conversion.
                    long take = Math.min(rate, from - phase);
                    sum += value * take;
                    phase += take;
                    if (phase == from) {
                        out = emit(result, out, (int) (sum / from));
                        phase = rate - take;
                        sum = value * phase;
                    }
                } else {
                    while (phase < rate) {
                        int sample = rate == from ? value : (int) (last + (value - last) * phase / rate);
                        out = emit(result, out, sample);
                        phase += from;
                    }
                    phase -= rate;
                    last = value;
                }
            }
            return result;
        }

        private int emit(byte[] result, int at, int value) {
            for (int c = 0; c < channels; c++) {
                result[at++] = (byte) value;
                result[at++] = (byte) (value >> 8);
            }
            return at;
        }

        private static int mono(byte[] pcm, int at, int channels) {
            int sum = 0;
            for (int i = 0; i < channels; i++, at += 2)
                sum += (pcm[at] & 255) | pcm[at + 1] << 8;
            return sum / channels;
        }
    }
}
