package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Parallelism is live. Each new paper keeps the attempt limit set when it was opened. */
record StudioSchedule(int parallel, int attempts) {
    static final StudioSchedule INITIAL = new StudioSchedule(2, 10);
    private static final String CATEGORY = "studio", FILE = "schedule.txt";
    private static final Pattern LINE_BREAK = Pattern.compile("\\R");
    private static final Pattern FIELDS = Pattern.compile(
            "并行论文\\h*=\\h*([0-9０-９]{1,2})\\h*\n每步轮次\\h*=\\h*([0-9０-９]{1,3})");

    StudioSchedule {
        if (parallel < 1 || parallel > 64 || attempts < 1 || attempts > 999) {
            throw new IllegalArgumentException("请检查并行论文和每步轮次。");
        }
    }

    String template() {
        return """
                # 并行论文填 1 到 64。同时进行的研究可能增加本机负载和方案用量。
                # 缩减上限不会中止已发出的请求，后续轮次按新上限排队。
                # 每步轮次填 1 到 999，只适用于新论文。旧论文保留开题时的上限。
                # 论文研究每轮可有多次模型请求。用完一组需要你决定是否继续。
                # 抽卡每批只启动一轮，断线可在同一轮内接续，不受每步轮次影响。
                """ + fields();
    }

    private String fields() {
        return "并行论文=" + parallel + "\n每步轮次=" + attempts + "\n";
    }

    static StudioSchedule load(Path profile) throws IOException {
        return decode(ProfileFiles.read(profile, CATEGORY, FILE, 128));
    }

    private static StudioSchedule parse(String text) throws IOException {
        var match = FIELDS.matcher(text.strip());
        if (match.matches()) {
            try {
                return new StudioSchedule(Integer.parseInt(match.group(1)), Integer.parseInt(match.group(2)));
            } catch (IllegalArgumentException ignored) {
                // Show only the field ranges, never an untrusted value.
            }
        }
        throw new IOException("并行论文填 1 到 64，每步轮次填 1 到 999。");
    }

    private static StudioSchedule decode(Optional<byte[]> bytes) throws IOException {
        if (bytes.isEmpty()) return INITIAL;
        String stored = new String(bytes.orElseThrow(), UTF_8);
        var schedule = parse(stored);
        if (!stored.equals(schedule.fields())) throw new IOException("请核对本机调度设置。");
        return schedule;
    }

    StudioSchedule save(Path profile, String form) throws IOException {
        if (form == null || form.length() > 4096) throw new IOException("请保留两行设置。");
        // Split every supported line break before dropping comments so they cannot hide a second setting.
        var next = parse(LINE_BREAK.splitAsStream(form).filter(row -> !row.strip().startsWith("#"))
                .collect(java.util.stream.Collectors.joining("\n")));
        ProfileFiles.update(profile, CATEGORY, FILE, old -> {
            if (!equals(decode(old))) throw new IOException("调度设置已变化，请重新打开。");
            return next.fields().getBytes(UTF_8);
        });
        return next;
    }
}
