package com.xenoamess.cyan_potion.laevateinn.leandesk;

import com.xenoamess.cyan_potion.laevateinn.lean.LeanToolchains;
import com.xenoamess.cyan_potion.laevateinn.notebook.Notebook;
import com.xenoamess.cyan_potion.laevateinn.storage.PaperStore;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Per-edition Lean scratch source. Never writes to a working proof module or invokes Lean. */
public final class LeanDesk {
    private static final String START = "-- Write or paste your Lean proof for this edition here.\n";
    private static final String HEADER = "-- LeanDesk draft | Lean ";
    private static final int MAX_BYTES = 1024 * 1024;
    private static final String DISCLAIMER = "\n仅做文本检查。未重放 Lean，未执行本机 Comparator 或官方核验。";

    private LeanDesk() {}

    /** Read only the selected paper. The report omits source text, identifiers and machine paths. */
    public static String report(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        return open(notebook, paperId, edition).summary();
    }

    /** Local editor only. The stored source is returned verbatim, without the generated lock comment. */
    public static String template(Notebook notebook, String paperId, int edition, Path gameHome, Path profile)
            throws IOException {
        var view = open(notebook, paperId, edition);
        return view.draft.map(Draft::source).orElse(START);
    }

    /** Save one versioned evidence file through the desk's local Git, leaving workflow credit unchanged. */
    public static String save(Notebook notebook, String paperId, int edition, Path gameHome, Path profile, String form)
            throws IOException {
        if (form == null || form.isBlank() || form.strip().equals(START.strip())) {
            throw new IOException("请写入或粘贴本版的 Lean 源码。");
        }
        if (form.length() > MAX_BYTES || form.getBytes(UTF_8).length > MAX_BYTES) {
            throw new IOException("草稿超出 1 MiB，请分出本版要编辑的证明。");
        }
        if (form.codePoints().anyMatch(c -> Character.getType(c) == Character.SURROGATE
                || Character.isISOControl(c) && c != '\n' && c != '\r' && c != '\t')) {
            throw new IOException("请移除无效字符或控制符。");
        }
        synchronized (notebook) {
            var view = open(notebook, paperId, edition);
            if (!view.editable) throw new IOException("仅能保存最新可编辑稿的 Lean 草稿。请重新选择稿件。");
            // An unchanged save must not attach today's lock to yesterday's proof.
            var draft = view.draft.filter(previous -> previous.source.equals(form))
                    .orElseGet(() -> new Draft(view.lock, form));
            try {
                notebook.store().saveEvidence(paperId, path(edition), draft.bytes());
            } catch (IOException failure) {
                throw new IOException("未能确认草稿已记入本地 Git。请先检查本篇文件和未提交的修改。");
            }
            String change = view.draft.map(previous -> difference(previous.source, form)).orElse("首次保存");
            return "Lean 草稿已保存  ·  " + change + "\n"
                    + new View(edition, true, view.lock, Optional.of(draft), view.comparison).summary();
        }
    }

    private static View open(Notebook notebook, String paperId, int edition) throws IOException {
        if (edition < 1) throw new IOException("请先保存并选择一个稿件版本。");
        try {
            var store = notebook.store();
            var paper = store.open(paperId);
            store.readVersion(paperId, edition);
            boolean editable = notebook.kind(paperId) == Notebook.Kind.NOTES && paper.versions().size() == edition;
            var draft = read(store, paperId, edition);
            Optional<Draft> previous = Optional.empty();
            if (edition > 1) {
                try {
                    previous = read(store, paperId, edition - 1);
                } catch (IOException ignored) {
                    // A damaged earlier draft cannot block the selected edition.
                }
            }
            return new View(edition, editable, lock(paper.directory()), draft, previous);
        } catch (IOException invalid) {
            throw new IOException("请核对所选稿件存档、草稿文件及本篇目录的读取权限。");
        }
    }

    private static String path(int edition) {
        return String.format(Locale.ROOT, "lean/DraftV%03d.lean", edition);
    }

    private static String lock(Path paper) {
        try {
            return LeanToolchains.readLock(paper).map(tag -> LeanToolchains.choose(tag).version()).orElse("pending");
        } catch (IOException invalid) {
            return "unresolved";
        }
    }

    private static String label(String lock) {
        return switch (lock) {
            case "pending" -> "未锁定，请在重放前固定具体版本";
            case "unresolved" -> "无法核实，请核对 lean-toolchain";
            default -> lock + (LeanToolchains.choose(lock).prerelease() ? "（预发布版）" : "");
        };
    }

    private static Optional<Draft> read(PaperStore store, String id, int edition) throws IOException {
        var bytes = store.readEvidence(id, path(edition));
        if (bytes.isEmpty()) return Optional.empty();
        if (bytes.get().length > MAX_BYTES + 128) throw new IOException();
        String text = UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.get())).toString();
        int end = text.indexOf('\n');
        if (!text.startsWith(HEADER) || end < HEADER.length()) throw new IOException();
        String lock = text.substring(HEADER.length(), end);
        if (!lock.equals("pending") && !lock.equals("unresolved")) {
            try {
                var tag = LeanToolchains.choose(lock);
                if (tag.version().equals("stable") || !tag.version().equals(lock)) throw new IOException();
            } catch (IllegalArgumentException invalid) {
                throw new IOException();
            }
        }
        return Optional.of(new Draft(lock, text.substring(end + 1)));
    }

    private record Draft(String lock, String source) {
        byte[] bytes() {
            return (HEADER + lock + "\n" + source).getBytes(UTF_8);
        }
    }

    private record View(int edition, boolean editable, String lock, Optional<Draft> draft, Optional<Draft> comparison) {
        String summary() {
            var text = new StringBuilder("Lean 源码  ·  第 ").append(edition).append(" 版")
                    .append(editable ? "  ·  本机草稿" : "  ·  只读")
                    .append("\n本篇当前版本锁  ·  ").append(label(lock));
            if (draft.isEmpty()) {
                text.append("\n本版尚无 Lean 草稿。")
                        .append(editable ? "请在本机编辑框中手写或粘贴源码后保存。" : "请切换到最新可编辑稿。");
            } else {
                Draft saved = draft.get();
                text.append("\n保存时版本锁  ·  ").append(label(saved.lock));
                if (!saved.lock.equals(lock)) text.append("\n版本锁有变化，请在当前环境重新核对依赖和证明。");
                text.append('\n').append(LeanScan.describe(saved.source));
                if (edition > 1) {
                    text.append("\n与上一版草稿比较  ·  ")
                            .append(comparison.map(old -> difference(old.source, saved.source))
                                    .orElse("无可读的上一版草稿"));
                }
            }
            return text.append(DISCLAIMER).toString();
        }
    }

    private static String difference(String previous, String current) {
        if (previous.equals(current)) return "源码相同";
        var before = previous.lines().iterator();
        var after = current.lines().iterator();
        int line = 1;
        while (before.hasNext() && after.hasNext()) {
            if (!before.next().equals(after.next())) return "首处差异在第 " + line + " 行";
            line++;
        }
        return before.hasNext() || after.hasNext() ? "首处差异在第 " + line + " 行" : "仅行尾换行有变化";
    }
}
