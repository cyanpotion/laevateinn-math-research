package com.xenoamess.cyan_potion.laevateinn;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Child JVM only. Native DLLs and models never enter the game's class loader. */
public final class KokoroWorker {
    private static final int SPEAKER = 28; // zf_044 in kokoro-multi-lang-v1_1, not index 44.
    static final int RATE = 24_000;
    private KokoroWorker() {}

    private static Class<?> api(String name) throws ReflectiveOperationException {
        return Class.forName("com.k2fsa.sherpa.onnx." + name);
    }

    private static Object build(String type, Object... fields) throws ReflectiveOperationException {
        Object builder = api(type).getMethod("builder").invoke(null);
        for (int i = 0; i < fields.length; i += 2) {
            Object value = fields[i + 1];
            Class<?> param = value instanceof Integer ? int.class : value.getClass();
            builder.getClass().getMethod("set" + fields[i], param).invoke(builder, value);
        }
        return builder.getClass().getMethod("build").invoke(builder);
    }

    public static void main(String[] args) throws Exception {
        var input = new DataInputStream(new BufferedInputStream(System.in));
        var output = new DataOutputStream(new BufferedOutputStream(System.out));
        Object kokoro = build("OfflineTtsKokoroModelConfig", "Model", "model.onnx", "Voices", "voices.bin",
                "Tokens", "tokens.txt", "Lexicon", "lexicon-us-en.txt,lexicon-zh.txt");
        Object model = build("OfflineTtsModelConfig", "Kokoro", kokoro,
                "NumThreads", Math.min(4, Runtime.getRuntime().availableProcessors()));
        Object config = build("OfflineTtsConfig", "Model", model);
        var type = api("OfflineTts");
        var tts = type.getConstructor(config.getClass()).newInstance(config);
        try {
            if (!(Integer.valueOf(103).equals(type.getMethod("getNumSpeakers").invoke(tts))
                    && Integer.valueOf(RATE).equals(type.getMethod("getSampleRate").invoke(tts))))
                throw new IOException("Unexpected voice pack");
            var generate = type.getMethod("generate", String.class, int.class, float.class);
            var samples = api("GeneratedAudio").getMethod("getSamples");
            output.writeInt(RATE);
            output.flush();
            while (true) {
                int size;
                try { size = input.readInt(); } catch (EOFException done) { return; }
                if (size <= 0 || size > 4096) throw new IOException("Invalid phrase size");
                byte[] bytes = new byte[size];
                input.readFully(bytes);
                float speed = input.readFloat();
                float volume = input.readFloat();
                Object audio = generate.invoke(tts, new String(bytes, StandardCharsets.UTF_8), SPEAKER, speed);
                var wave = (float[]) samples.invoke(audio);
                output.writeInt(wave.length * 2);
                for (float sample : wave) {
                    int signed = Math.round(Math.clamp(sample * volume, -1f, 1f) * 32767f);
                    output.writeByte(signed);
                    output.writeByte(signed >> 8);
                }
                output.flush();
            }
        } finally {
            type.getMethod("release").invoke(tts);
        }
    }
}
