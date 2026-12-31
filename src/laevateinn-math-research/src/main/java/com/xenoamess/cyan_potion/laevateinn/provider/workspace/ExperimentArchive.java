package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.xenoamess.cyan_potion.laevateinn.orchestration.OutboundMaterial;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Author-only replay notes. Never treat a saved note as a submission or run another process to populate it. */
final class ExperimentArchive {
    // Match a whole, direct script invocation. No pipelines, expansions, redirects or trailing commands.
    // Unknown forms still run normally and retain the ordinary command log.
    private static final Pattern SCRIPT = Pattern.compile(
            "(?i)(?<runner>python(?:3(?:\\.\\d+)?)?|py|node|julia|Rscript|lean|sh|bash|call|cmd)"
                    + "(?:\\.exe)?\\h+(?<flags>(?:-B\\h+)?|(?:/d\\h+)?/c\\h+)"
                    + "(?<path>\"[\\p{L}\\p{N}_./\\\\ -]+\"|[\\p{L}\\p{N}_./\\\\-]+)"
                    + "(?:\\h+(?:--(?:seed|iterations|trials|count|limit)(?:=|\\h+))?-?\\d+(?:\\.\\d+)?)*+");

    private ExperimentArchive() { }

    static String script(String command) {
        var match = SCRIPT.matcher(command.strip());
        if (!match.matches()) return null;
        String runner = match.group("runner").toLowerCase(Locale.ROOT);
        String flags = match.group("flags").strip();
        if (java.io.File.separatorChar != '\\' && match.group("path").indexOf('\\') >= 0) return null;
        String path = match.group("path").replace('\\', '/');
        if (path.startsWith("\"")) path = path.substring(1, path.length() - 1);
        if (path.startsWith("./")) path = path.substring(2);
        if (path.startsWith("/") || path.startsWith(".") || path.startsWith("-") || path.contains("/.")) return null;
        String suffix = path.substring(path.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        if (runner.startsWith("py"))
            return (flags.isEmpty() || flags.equals("-B")) && suffix.equals("py") ? path : null;
        if (runner.equals("cmd")) {
            if (!flags.toLowerCase(Locale.ROOT).endsWith("/c")) return null;
        } else if (!flags.isEmpty()) return null;
        boolean compatible = switch (runner) {
            case "node" -> suffix.equals("js") || suffix.equals("mjs") || suffix.equals("cjs");
            case "julia" -> suffix.equals("jl");
            case "rscript" -> suffix.equals("r");
            case "lean" -> suffix.equals("lean");
            case "bash", "sh" -> suffix.equals("sh");
            case "call", "cmd" -> java.io.File.separatorChar == '\\'
                    && (suffix.equals("cmd") || suffix.equals("bat"));
            default -> false;
        };
        return compatible ? path : null;
    }

    record Output(String tool, String header, String path, String hash, String result) {
        static Output submitted(String result) {
            int split = result.indexOf('\n') + 1;
            return new Output("run_experiment", result.substring(0, split), null,
                    digest(result.substring(split)), result);
        }

        @Override public String toString() { return "Experiment output"; }
    }

    @FunctionalInterface interface Completed {
        void record(Output output) throws IOException;
    }

    /** Compare the command log with the actual pipe frames. Filtered or replaced output is not replay material. */
    static final class Observation {
        private final MessageDigest raw = sha256();
        private final Completed completed;
        private final StringBuilder pending = new StringBuilder();

        Observation(Completed completed) { this.completed = completed; }

        boolean append(String frame, boolean finished) {
            // Check full lines, including those split across pipe reads. The author may see more
            // than an anonymous experiment may retain, including in an oversized command log.
            if (frame.indexOf('\0') >= 0) return false;
            raw.update(frame.getBytes(UTF_8));
            int end = finished ? frame.length() : frame.lastIndexOf('\n') + 1;
            if (finished || end > 0) {
                try {
                    OutboundMaterial.check(pending.append(frame, 0, end).toString(), true);
                } catch (IOException sensitive) {
                    return false;
                }
                pending.setLength(0);
            }
            pending.append(frame, end, frame.length());
            return true;
        }

        CommandTranscript.Archive with(CommandTranscript.Archive archive) {
            return (tool, header, output) -> {
                String path = archive.save(tool, header, output);
                if (path != null) {
                    try {
                        // Reuse the host's screened transcript, never reread mutable files as evidence.
                        // Large output already lives in the command log and needs no second copy in JSON.
                        var body = output.large() ? null : new ByteArrayOutputStream();
                        var screened = sha256();
                        output.copyTo(new DigestOutputStream(body == null ? OutputStream.nullOutputStream() : body, screened));
                        byte[] digest = raw.digest();
                        if (MessageDigest.isEqual(digest, screened.digest()))
                            completed.record(new Output(tool, header, path, HexFormat.of().formatHex(digest),
                                    body == null ? null : header + body.toString(UTF_8)));
                    } catch (IOException | RuntimeException unavailable) {
                        // Returning the original output does not depend on the optional experiment note.
                    }
                }
                return path;
            };
        }
    }

    static String note(String command, String path, String source, Output output, String lock) {
        int exit = Integer.parseInt(output.header().substring("exit=".length()).strip());
        var note = JsonNodeFactory.instance.objectNode()
                .put("tool", output.tool()).put("automatic", output.path() != null)
                .put("command", command).put("source_path", path).put("source", source)
                .put("exit_code", exit).put("status", exit == 0 ? "succeeded" : "failed")
                .put("command_sha256", digest(command))
                .put("source_sha256", digest(source))
                .put("input_sha256", digest(command + "\0" + path + "\0" + source))
                .put("output_sha256", output.hash());
        if (output.result() != null) note.put("result", output.result());
        if (output.path() != null) note.put("output_path", output.path());
        // Describe the host we actually observed. A requested lock does not prove which executable ran.
        var environment = note.putObject("environment").put("os", System.getProperty("os.name"))
                .put("os_version", System.getProperty("os.version")).put("arch", System.getProperty("os.arch"))
                .put("shell", java.io.File.separatorChar == '\\' ? "cmd.exe" : "/bin/sh");
        if (!lock.isBlank()) environment.put("requested_lean_lock", lock);
        note.put("environment_sha256", digest(environment.toString()));
        return note.toString();
    }

    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException unavailable) { throw new IllegalStateException(unavailable); }
    }

    private static String digest(String text) {
        return HexFormat.of().formatHex(sha256().digest(text.getBytes(UTF_8)));
    }
}
