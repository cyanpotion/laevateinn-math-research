package com.xenoamess.cyan_potion.laevateinn;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.xenoamess.cyan_potion.laevateinn.autopilot.ResearchPilot;
import com.xenoamess.cyan_potion.laevateinn.budget.BudgetLog;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.provider.PublicationUpdates;
import com.xenoamess.cyan_potion.laevateinn.provider.ResearchProvider;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore.Paper;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.WRITE;

/** A local copy of one exchange at the game/provider boundary, independent of workflow state. */
public final class ProjectConversation {
    private static final JsonMapper JSON = JsonMapper.builder(JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxStringLength(Integer.MAX_VALUE).build())
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
            .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private static final DateTimeFormatter UTC = DateTimeFormatter
            .ofPattern("uuuuMMdd'T'HHmmss.SSSSSSSSS'Z'", Locale.ROOT).withZone(ZoneOffset.UTC);
    private static final Pattern NAME = Pattern.compile(
            "\\d{8}T\\d{6}\\.\\d{9}Z-[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}\\.json");

    // Only this allowlist reaches disk. No provider, account, tool session or exception is serialized.
    record Turn(int schema, String paperId, String requestId, String startedAt, String finishedAt,
                String role, String mode, String model, String effort, int step, String status,
                String instructions, String input, String answer, List<String> sources) {
        Turn {
            if (schema != 1 || paperId.isBlank() || !UUID.fromString(requestId).toString().equals(requestId)
                    || !role.equals("COORDINATOR") && !role.equals("INDEPENDENT")
                    || step < 0 || step > 7) throw new IllegalArgumentException();
            Instant.parse(startedAt);
            Instant.parse(finishedAt);
            StudioExecution.Mode.valueOf(mode);
            Objects.requireNonNull(model);
            Objects.requireNonNull(effort);
            Objects.requireNonNull(instructions);
            Objects.requireNonNull(input);
            sources = List.copyOf(sources);
            switch (status) {
                case "ANSWERED", "NO_SOURCE" -> {
                    if (answer == null || answer.isBlank()) throw new IllegalArgumentException();
                }
                case "ACCEPTED_WITHOUT_ANSWER", "REJECTED", "UNKNOWN", "INTERRUPTED" -> {
                    if (answer != null) throw new IllegalArgumentException();
                }
                default -> throw new IllegalArgumentException();
            }
        }

        private String filename() {
            return UTC.format(Instant.parse(startedAt)) + "-" + requestId + ".json";
        }

        @Override public String toString() { return "Project conversation " + requestId; }
    }

    /** Pin the directory once per delegation, independently of the paper currently open on screen. */
    record Location(String paperId, Path root, Object key) {
        Location(Paper paper) throws IOException {
            this(paper.id(), paper.directory(), directoryKey(paper.directory()));
        }
    }

    private final Location location;
    private final Instant startedAt = Instant.now();
    private final String requestId, role, mode, model, effort;
    private final int step;
    private final Message message;
    private String status = "UNKNOWN";
    private String answer;
    private List<String> sources = List.of();

    ProjectConversation(Paper paper, ResearchProvider.Request request, StudioExecution.Mode mode, int step)
            throws IOException {
        this(new Location(paper), request, mode, step);
    }

    ProjectConversation(Location location, ResearchProvider.Request request, StudioExecution.Mode mode, int step) {
        this.location = location;
        requestId = request.id().toString();
        role = request.independent() ? "INDEPENDENT" : "COORDINATOR";
        this.mode = mode.name();
        model = request.model();
        effort = request.effort();
        this.step = step;
        message = request.message();
    }

    void received(ResearchProvider.Result result, boolean missingSource) {
        sources = result.searchSources();
        if (result.text().isBlank()) {
            status = "ACCEPTED_WITHOUT_ANSWER";
        } else {
            answer = result.text();
            status = missingSource ? "NO_SOURCE" : "ANSWERED";
        }
    }

    void failed(ResearchPilot.Delivery delivery) {
        // A mandatory search can fail after a full reply has already reached the game.
        if (answer == null) status = switch (delivery) {
            case ACCEPTED -> "ACCEPTED_WITHOUT_ANSWER";
            case REJECTED -> "REJECTED";
            case UNKNOWN -> "UNKNOWN";
        };
    }

    void interrupted() {
        if (answer == null) status = "INTERRUPTED";
    }

    Path save(PublicationUpdates updates) throws IOException {
        var turn = new Turn(1, location.paperId(), requestId, startedAt.toString(), Instant.now().toString(),
                role, mode, model, effort, step, status, message.instructions(), message.input(), answer,
                updates == null ? sources : updates.includeIn(sources));
        Path root = location.root();
        if (!location.key().equals(directoryKey(root))) throw new IOException();
        Path parent = root.resolve("private");
        ensureDirectory(parent, false);
        Path folder = parent.resolve("conversation");
        ensureDirectory(folder, true);
        var key = directoryKey(folder);
        if (!location.key().equals(directoryKey(root))) throw new IOException();
        Path target = folder.resolve(turn.filename());
        Path staged = Files.createTempFile(folder, ".turn-", ".tmp");
        var owned = RecoveryFiles.inspect(staged);
        boolean linked = false;
        try {
            restrict(staged, false);
            if (!key.equals(directoryKey(folder)) || !owned.key().equals(RecoveryFiles.fileKey(staged)))
                throw new IOException();
            try (var output = Files.newOutputStream(staged, WRITE, NOFOLLOW_LINKS)) {
                JSON.writerWithDefaultPrettyPrinter().writeValue(output, turn);
            }
            if (!key.equals(directoryKey(folder)) || !owned.key().equals(RecoveryFiles.fileKey(staged)))
                throw new IOException();
            // ATOMIC_MOVE permits replacement. Publish without clobbering a concurrent writer.
            if (File.separatorChar == '\\') Files.move(staged, target);
            else {
                Files.createLink(target, staged);
                linked = true;
            }
            return target;
        } finally {
            if (key.equals(directoryKey(folder)) && Files.exists(staged, NOFOLLOW_LINKS)
                    && (linked ? owned.attributes().fileKey().equals(RecoveryFiles.attributes(staged).fileKey())
                    : owned.key().equals(RecoveryFiles.fileKey(staged)))) Files.delete(staged);
        }
    }

    /** Only public model slugs, never free text, credentials or selection placeholders. */
    public static boolean usableModel(String model) {
        return switch (BudgetLog.modelId(model).toLowerCase(Locale.ROOT)) {
            case "unknown", "default", "auto", "none", "null", "unset", "undefined",
                    "unspecified", "unreported", "unavailable" -> false;
            default -> StudioDialogue.safe(model);
        };
    }

    /** Answered coordinator and independent requests, in order of first use on this paper. */
    public static List<String> codexModels(Paper paper) throws IOException {
        var models = new LinkedHashSet<String>();
        try {
            // File names sort by the UTC start time. read verifies that time, the request and the paper.
            for (var file : files(paper)) {
                var turn = read(paper, file);
                if (turn.mode().equals("CODEX") && turn.status().equals("ANSWERED") && usableModel(turn.model()))
                    models.add(turn.model());
            }
        } catch (IOException | RuntimeException invalid) {
            throw new IOException("无法核对本篇对话中的模型记录。");
        }
        return List.copyOf(models);
    }

    static List<Path> files(Paper paper) throws IOException {
        Path folder = paper.directory().resolve("private/conversation");
        Object key;
        try {
            key = directoryKey(folder);
        } catch (NoSuchFileException absent) {
            return List.of();
        }
        try (var entries = Files.list(folder)) {
            var files = entries.filter(path -> NAME.matcher(path.getFileName().toString()).matches()).sorted().toList();
            if (!key.equals(directoryKey(folder))) throw new IOException();
            return files;
        } catch (UncheckedIOException failure) {
            throw failure.getCause();
        }
    }

    static Turn read(Paper paper, Path file) throws IOException {
        if (!paper.directory().resolve("private/conversation").equals(file.getParent())
                || !NAME.matcher(file.getFileName().toString()).matches()) throw new IOException();
        try {
            var turn = JSON.readValue(RecoveryFiles.read(file), Turn.class);
            if (!paper.id().equals(turn.paperId()) || !file.getFileName().toString().equals(turn.filename()))
                throw new IOException();
            return turn;
        } catch (IOException | RuntimeException invalid) {
            // Parser diagnostics may include the player's private text.
            throw new IOException("本篇对话文件不可读或与请求不符。");
        }
    }

    private static Object directoryKey(Path dir) throws IOException {
        var entry = RecoveryFiles.inspect(dir);
        if (!entry.attributes().isDirectory()) throw new IOException();
        return entry.key();
    }

    private static void ensureDirectory(Path dir, boolean privateFolder) throws IOException {
        try {
            Files.createDirectory(dir);
            if (privateFolder) restrict(dir, true);
        } catch (FileAlreadyExistsException existing) {
            directoryKey(dir);
        }
    }

    // Only newly created private entries. Never change permissions on existing player data.
    static void restrict(Path path, boolean folder) throws IOException {
        var posix = Files.getFileAttributeView(path, PosixFileAttributeView.class, NOFOLLOW_LINKS);
        if (posix != null) {
            posix.setPermissions(PosixFilePermissions.fromString(folder ? "rwx------" : "rw-------"));
            return;
        }
        var acl = Files.getFileAttributeView(path, AclFileAttributeView.class, NOFOLLOW_LINKS);
        if (acl == null) throw new IOException();
        acl.setAcl(List.of(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(acl.getOwner())
                .setPermissions(EnumSet.allOf(AclEntryPermission.class)).build()));
    }
}
