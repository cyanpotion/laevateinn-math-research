import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;

/** CPU-only latency probe. Accepts already phonemized test lines, never player data. */
public final class KokoroBench {
    private record Sample(int id, long[] tokens, float[] style) {}

    private static long now() { return System.nanoTime(); }

    private static void run(OrtEnvironment environment, OrtSession session, Sample line, int pass, boolean sherpa) throws Exception {
        long start = now();
        try (var ids = OnnxTensor.createTensor(environment, new long[][]{line.tokens()});
             var voice = OnnxTensor.createTensor(environment, new float[][]{line.style()});
             var speed = OnnxTensor.createTensor(environment, new float[]{1.0f});
             var result = session.run(Map.of(sherpa ? "tokens" : "input_ids", ids, "style", voice, "speed", speed))) {
            float[] samples = (float[]) result.get(sherpa ? "audio" : "waveform").orElseThrow().getValue();
            long elapsed = now() - start;
            double energy = 0;
            for (var v : samples) energy += v * v;
            if (!(energy > 0) || !Double.isFinite(energy))
                throw new IllegalStateException("Invalid PCM for line " + line.id());
            System.out.printf(Locale.ROOT, "%d,%d,%d,%d,%.3f%n",
                    pass, line.id(), line.tokens().length, samples.length, elapsed / 1e6);
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 5) throw new IllegalArgumentException(
                "Usage: KokoroBench model.onnx voice.bin lines.tsv threads passes");
        long start = now();
        int threads = Integer.parseInt(args[3]), passes = Integer.parseInt(args[4]);
        if (threads <= 0 || passes <= 0) throw new IllegalArgumentException("Expected positive threads and passes");
        var styles = ByteBuffer.wrap(Files.readAllBytes(Path.of(args[1]))).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
        var lines = Files.readAllLines(Path.of(args[2]));
        var data = new Sample[lines.size()];
        for (int i = 0; i < lines.size(); i++) {
            var tokens = Arrays.stream(lines.get(i).split("\t")[1].split(",")).mapToLong(Long::parseLong).toArray();
            var style = new float[256];
            styles.get((tokens.length - 2) * style.length, style);
            data[i] = new Sample(i + 1, tokens, style);
        }
        try (var environment = OrtEnvironment.getEnvironment(); var options = new OrtSession.SessionOptions()) {
            options.setIntraOpNumThreads(threads);
            options.setInterOpNumThreads(1);
            options.addConfigEntry("session.intra_op.allow_spinning", "0");
            try (var session = environment.createSession(args[0], options)) {
                System.out.printf(Locale.ROOT, "# setup_ms=%.3f%n", (now() - start) / 1e6);
                System.out.println("pass,line,tokens,samples,ms");
                boolean sherpa = session.getInputNames().contains("tokens");
                run(environment, session, data[0], 0, sherpa);
                for (int pass = 1; pass <= passes; pass++) {
                    for (var line : data) run(environment, session, line, pass, sherpa);
                }
            }
        }
    }
}
