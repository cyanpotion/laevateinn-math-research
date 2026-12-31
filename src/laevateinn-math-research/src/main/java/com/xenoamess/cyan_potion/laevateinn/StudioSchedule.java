package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.recovery.ProfileFiles;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Parallelism is live. Each new paper keeps the attempt limit set when it was opened. */
record StudioSchedule(int parallel, int attempts) {
    private static final int UNLIMITED = -1;
    static final StudioSchedule INITIAL = new StudioSchedule(UNLIMITED, UNLIMITED);
    private static final String CATEGORY = "studio", FILE = "schedule.txt";
    private static final Pattern LINE_BREAK = Pattern.compile("\\R");
    private static final Pattern FIELDS = Pattern.compile(
            "并行论文\\h*=\\h*(不限|[0-9０-９]+)\\h*\n每步轮次\\h*=\\h*(不限|[0-9０-９]+)");

    StudioSchedule {
        if ((parallel != UNLIMITED && parallel < 1) || (attempts != UNLIMITED && attempts < 1)) {
            throw new IllegalArgumentException("请检查并行论文和每步轮次。");
        }
    }

    String parallelText() {
        return parallel == UNLIMITED ? "不限" : Integer.toString(parallel);
    }

    String attemptsText() {
        return attempts == UNLIMITED ? "不限" : Integer.toString(attempts);
    }

    String template() {
        return """
                # 两项分别填「不限」或正整数。并行论文越多，本机负载和方案用量可能越高。
                # 调低并行上限不会中止已发出的请求，后续轮次按新上限排队。
                # 每步轮次指每组的轮次，修改后只适用于新论文。旧论文保留开题时的设置。
                # 每轮可有多次模型请求。选择「不限」仍受授权和研究预算约束。
                # 抽卡不受每步轮次影响。先整批检索一次，检索失败的原题各可补查一次，补查另计用量。
                # 断线后可在同一轮内接续，不重新抽卡。
                """ + fields();
    }

    private String fields() {
        return "并行论文=" + parallelText() + "\n每步轮次=" + attemptsText() + "\n";
    }

    static StudioSchedule load(Path profile) throws IOException {
        // The file only contains two canonical lines, at most 48 UTF-8 bytes even with two ten-digit values.
        return decode(ProfileFiles.read(profile, CATEGORY, FILE, 128));
    }

    private static int limit(String value) {
        return value.equals("不限") ? UNLIMITED : Integer.parseInt(value);
    }

    private static StudioSchedule parse(String text) throws IOException {
        var match = FIELDS.matcher(text.strip());
        if (match.matches()) {
            try {
                return new StudioSchedule(limit(match.group(1)), limit(match.group(2)));
            } catch (IllegalArgumentException ignored) {
                // Never echo an untrusted value.
            }
        }
        throw new IOException("并行论文和每步轮次请分别填「不限」或正整数。");
    }

    private static StudioSchedule decode(Optional<byte[]> bytes) throws IOException {
        if (bytes.isEmpty()) return INITIAL;
        String stored = new String(bytes.orElseThrow(), UTF_8);
        var schedule = parse(stored);
        if (!stored.equals(schedule.fields())) throw new IOException("请核对本机调度设置。");
        return schedule;
    }

    StudioSchedule save(Path profile, String form) throws IOException {
        if (form == null) throw new IOException("请保留两行设置。");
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
