package com.xenoamess.cyan_potion.laevateinn;

import org.lwjgl.stb.STBVorbisInfo;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.foreign.Arena;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;

import static org.lwjgl.stb.STBVorbis.*;

/** Holds only the compressed score and a small decode buffer. Owned by the music thread. */
final class StudioVorbis extends InputStream {
    private final Arena memory = Arena.ofConfined();
    private long handle;
    private ShortBuffer samples;

    static AudioInputStream open(InputStream input) throws IOException {
        var decoder = new StudioVorbis();
        try (input) {
            byte[] bytes = input.readAllBytes();
            if (bytes.length == 0) throw new IOException("Empty score");
            ByteBuffer data = decoder.memory.allocate(bytes.length).asByteBuffer().put(bytes).flip();
            int[] error = new int[1];
            decoder.handle = stb_vorbis_open_memory(data, error, null);
            if (decoder.handle == 0) throw new IOException("Invalid Vorbis score: " + error[0]);
            var info = STBVorbisInfo.create();
            stb_vorbis_get_info(decoder.handle, info);
            int rate = info.sample_rate();
            int frames = stb_vorbis_stream_length_in_samples(decoder.handle);
            if (info.channels() != 2 || rate != 32_000 || frames <= 0) {
                throw new IOException("Expected 32 kHz stereo Vorbis");
            }
            decoder.samples = decoder.memory.allocate(4 * (rate / 100), 2)
                    .asByteBuffer().order(ByteOrder.nativeOrder()).asShortBuffer();
            return new AudioInputStream(decoder, new AudioFormat(rate, 16, 2, true, false), frames);
        } catch (IOException | RuntimeException | Error failure) {
            decoder.close();
            throw failure;
        }
    }

    @Override public int read() throws IOException {
        throw new IOException("Read whole stereo frames");
    }

    @Override public int read(byte[] buffer, int offset, int bytes) throws IOException {
        if (handle == 0) throw new IOException("Closed Vorbis stream");
        if (bytes == 0) return 0;
        if (bytes < 4) throw new IOException("Incomplete frame");
        samples.clear().limit(Math.min(samples.capacity(), bytes / 4 * 2));
        int frames = stb_vorbis_get_samples_short_interleaved(handle, 2, samples);
        if (frames <= 0) return -1;
        ByteBuffer.wrap(buffer, offset, frames * 4).order(ByteOrder.LITTLE_ENDIAN)
                .asShortBuffer().put(samples.limit(frames * 2));
        return frames * 4;
    }

    @Override public void close() {
        if (!memory.scope().isAlive()) return;
        try {
            if (handle != 0) stb_vorbis_close(handle);
        } finally {
            handle = 0;
            memory.close();
        }
    }
}
