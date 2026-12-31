package com.xenoamess.cyan_potion.laevateinn.rules;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Per-profile consent metadata only. A fresh selection always revokes earlier excerpts. */
final class RuleSelectionStore {
    private static final String CATEGORY = "rules", FILE = "selection.json";
    private static final String ERROR = "规范目录或核准记录无法核对，请重新打开并检查本机设置。";
    private static final int LIMIT = 4 * 1024 * 1024;
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern REVISION = Pattern.compile("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}");
    private static final String RANGE = "[1-9][0-9]*+(?:-[1-9][0-9]*+)?";
    private static final Pattern RANGES = Pattern.compile(RANGE + "(?:," + RANGE + ")*+");
    private static final Pattern PART = Pattern.compile("[\\p{L}\\p{N}_-][\\p{L}\\p{N}_. -]*");
    private static final Pattern DEVICE = Pattern.compile("(?i)(?:con|prn|aux|nul|com[0-9]|lpt[0-9])(?:\\..*)?");
    private static final JsonMapper JSON = JsonMapper.builder().enable(
            DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    private RuleSelectionStore() {}

    // Older approvals only attest to one complete file version. Never infer their
    // excerpt digest from the current file, which may have changed in the meantime.
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Entry(String digest, String ranges, String excerptDigest) {
        Entry(String digest, String ranges) { this(digest, ranges, null); }

        Entry {
            require(digest != null && SHA256.matcher(digest).matches());
            require(ranges != null && RANGES.matcher(ranges).matches());
            require(excerptDigest == null || SHA256.matcher(excerptDigest).matches());
        }

        @Override public String toString() { return "Entry[redacted]"; }
    }

    record State(Path root, String identity, Map<String, Entry> approvals, String revision) {
        State {
            approvals = Map.copyOf(approvals);
            require(revision != null && (revision.isEmpty() || REVISION.matcher(revision).matches()));
            if (root == null) {
                require("".equals(identity) && approvals.isEmpty());
            } else {
                require(root.getFileSystem() == FileSystems.getDefault() && root.isAbsolute() && root.getParent() != null
                        && root.equals(root.normalize()) && !root.toString().startsWith("\\\\")
                        && root.toString().chars().noneMatch(Character::isISOControl));
                if (java.io.File.separatorChar == '\\') {
                    for (Path part : root) require(validName(part.toString()));
                }
                require(identity != null && SHA256.matcher(identity).matches() && !revision.isEmpty());
                var paths = new HashSet<Path>();
                for (String key : approvals.keySet()) {
                    for (String part : key.split("/", -1)) {
                        require(PART.matcher(part).matches() && validName(part));
                    }
                    require(paths.add(Path.of(key)));
                }
            }
        }

        @Override public String toString() { return "State[redacted]"; }
    }

    private static boolean validName(String part) {
        return !part.endsWith(".") && !part.endsWith(" ") && !DEVICE.matcher(part).matches();
    }

    private static void require(boolean condition) {
        if (!condition) throw new IllegalArgumentException(ERROR);
    }

    static State read(Path profile) throws IOException {
        try {
            return decode(ProfileFiles.read(profile, CATEGORY, FILE, LIMIT));
        } catch (IOException | RuntimeException invalid) {
            throw new IOException(ERROR);
        }
    }

    private static State decode(Optional<byte[]> bytes) throws IOException {
        if (bytes.isEmpty()) return new State(null, "", Map.of(), "");
        var data = bytes.orElseThrow();
        require(data.length <= LIMIT);
        var node = JSON.readTree(UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString());
        require(node.isObject() && node.size() == 4 && node.has("root") && node.path("approvals").isObject());
        var root = node.get("root").isNull() ? null : Path.of(node.get("root").textValue());
        require(root == null || root.toString().equals(node.get("root").textValue()));
        var entries = new HashMap<String, Entry>();
        for (var field : node.get("approvals").properties()) {
            var item = field.getValue();
            require(item.isObject() && item.size() == (item.has("excerptDigest") ? 3 : 2));
            require(!item.has("excerptDigest") || item.get("excerptDigest").isTextual());
            entries.put(field.getKey(), new Entry(item.path("digest").textValue(), item.path("ranges").textValue(),
                    item.path("excerptDigest").textValue()));
        }
        String revision = node.path("revision").textValue();
        require(revision != null && !revision.isEmpty());
        return new State(root, node.path("identity").textValue(), entries, revision);
    }

    static void save(Path profile, State expected, Map<String, Entry> approvals) throws IOException {
        if (expected == null) throw new IOException(ERROR);
        update(profile, expected, expected.root(), expected.identity(), approvals);
    }

    static void select(Path profile, Path root, String identity) throws IOException {
        update(profile, null, root, identity, Map.of());
    }

    private static void update(Path profile, State expected, Path root, String identity, Map<String, Entry> approvals)
            throws IOException {
        try {
            var next = new State(root, identity, approvals, UUID.randomUUID().toString());
            var node = JSON.createObjectNode().put("root", root == null ? null : root.toString())
                    .put("identity", identity).put("revision", next.revision());
            node.set("approvals", JSON.valueToTree(next.approvals()));
            byte[] data = JSON.writeValueAsBytes(node);
            require(data.length <= LIMIT);
            ProfileFiles.update(profile, CATEGORY, FILE, current -> {
                // Only an explicit return to the bundled rules can repair an unreadable selection.
                if (expected != null) require(expected.equals(decode(current)));
                else if (root != null) decode(current);
                return data;
            });
        } catch (IOException | RuntimeException invalid) {
            throw new IOException(ERROR);
        }
    }
}
