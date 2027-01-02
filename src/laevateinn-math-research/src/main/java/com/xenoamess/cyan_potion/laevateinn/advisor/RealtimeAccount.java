package com.xenoamess.cyan_potion.laevateinn.advisor;

import com.xenoamess.cyan_potion.laevateinn.codex.CodexAppServer;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexNetwork;
import com.xenoamess.cyan_potion.laevateinn.codex.CodexRealtime;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/** One explicit voice call. The game's ChatGPT token is never eligible for audio or transcription. */
public final class RealtimeAccount implements AutoCloseable {
    private char[] key;

    private RealtimeAccount(char[] key) { this.key = key; }

    /** Only the purpose-specific variable can be selected, and only by the desktop confirmation dialog. */
    public static RealtimeAccount capture() { return fromEnvironment(System::getenv); }

    static RealtimeAccount fromEnvironment(Function<String, String> environment) {
        return capture(environment.apply("LAEVATEINN_REALTIME_API_KEY"));
    }

    public static RealtimeAccount capture(String input) {
        if (input == null) return null;
        var value = input.toCharArray();
        try {
            return captureChars(value);
        } finally {
            Arrays.fill(value, '\0');
        }
    }

    /** The caller owns the password field buffer and should erase it immediately. */
    public static RealtimeAccount captureChars(char[] input) {
        if (input == null || input.length < 4 || input[0] != 's' || input[1] != 'k' || input[2] != '-') return null;
        for (char c : input) if (c <= 32 || c >= 127) return null;
        return new RealtimeAccount(input.clone());
    }

    /** Backing Codex thread only. The realtime voice model is selected by the native service. */
    public String model() { return "gpt-5.4"; }

    public synchronized boolean current() { return key != null; }

    @Override public synchronized void close() {
        if (key != null) Arrays.fill(key, '\0');
        key = null;
    }

    @Override public String toString() { return "RealtimeAccount[redacted]"; }

    public CodexRealtime open(Path executable, Path profile, CodexNetwork network, boolean english,
                              BooleanSupplier active) throws IOException {
        String credential;
        synchronized (this) {
            try {
                if (!current() || !active.getAsBoolean()) throw new IOException("Missing voice call confirmation");
                credential = new String(key);
            } finally {
                close();
            }
        }
        var state = profile.resolve("realtime").resolve(UUID.randomUUID().toString());
        var start = new CodexRealtime.Start(CodexRealtime.Version.V2, CodexRealtime.Transport.WEBSOCKET,
                CodexRealtime.Output.AUDIO, null);
        return CodexAppServer.openRealtime(executable, state, credential, network, model(),
                Advisor.chatInstructions(false, false, english), start, active);
    }
}
