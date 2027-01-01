package com.xenoamess.cyan_potion.laevateinn.autopilot;

import com.xenoamess.cyan_potion.laevateinn.autopilot.ReferenceSourceCandidates.Work;
import com.xenoamess.cyan_potion.laevateinn.autopilot.Stage.Context;
import com.xenoamess.cyan_potion.laevateinn.sources.PublicPreprint;
import com.xenoamess.cyan_potion.laevateinn.sources.SourceDesk;
import com.xenoamess.cyan_potion.laevateinn.sources.SourceDesk.Availability;

import java.io.IOException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** Source acquisition and local diagnostics. Progress and gaps expose only bibliography numbers. */
final class ReferenceStageSources {
    private static final String NUMBER = ReferenceStageInventory.NUMBER;
    private static final Pattern IDS = Pattern.compile("R" + NUMBER + "(?:、R" + NUMBER + ")*+");

    private static final Pattern PDF_PAGE = Pattern.compile("(?i)PDF\\h+p\\.\\h*(" + NUMBER + ")");
    private static final String OUTSIDE = " 页不在登记范围内，请核对版本和实际页序，按原件补登记。";
    private static final Pattern PAGE_GAP = Pattern.compile("[RC]" + NUMBER + " 指定的 PDF 第 (" + NUMBER + ")"
            + Pattern.quote(OUTSIDE));

    private ReferenceStageSources() { }

    enum Missing {
        FETCH("未能取得可核对的公开原文，继续查证。"),
        TIMEOUT("获取公开原文超时，请重试同一版本。"),
        CONNECTION("获取公开原文时连接失败，请重试同一版本。"),
        HTTP_STATUS("原文站点未返回成功状态，请重新核对公开出处。"),
        RESPONSE_FORMAT("原文站点返回的文件或响应格式不符，请核对公开出处。"),
        DOCUMENT("原文未通过文件或版本核验，请核对引用版本及原文。"),
        OTHER_SITE("本机不能直接下载该站的原文，继续查证公开版本。");

        final String detail;
        Missing(String detail) { this.detail = detail; }

        static Missing from(IOException error) {
            // A client exception may carry a URL or proxy details. Only the typed cause is public.
            if (!(error instanceof PublicPreprint.FetchException failure)) return FETCH;
            return switch (failure.failure()) {
                case TIMEOUT -> TIMEOUT;
                case CONNECTION -> CONNECTION;
                case HTTP_STATUS -> HTTP_STATUS;
                case RESPONSE_FORMAT -> RESPONSE_FORMAT;
                case DOCUMENT -> DOCUMENT;
            };
        }
    }

    static Map<String, Missing> obtain(Context c, ResearchPilot.Preprints lookup, BooleanSupplier active, Consumer<String> progress)
            throws InterruptedException {
        return obtain(c, null, lookup, active, progress);
    }

    static Map<String, Missing> obtain(Context c, Stage.Answer answer, ResearchPilot.Preprints lookup,
                                       BooleanSupplier active, Consumer<String> progress) throws InterruptedException {
        if (answer != null && (answer.blindReadOnly() || !ReferenceSubmission.isAudit(answer.data()))) return Map.of();
        BooleanSupplier current = () -> {
            try {
                return active.getAsBoolean() && c.notebook().run(c.id()).filter(c.run()::acceptsConversation).isPresent();
            } catch (IOException | SecurityException changed) {
                return false;
            }
        };
        try {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            if (!current.getAsBoolean()) return Map.of();
            var index = ReferenceStageInventory.read(c);
            c.ensureCurrent();
            if (!current.getAsBoolean()) return Map.of();
            if (SourceDesk.collectWorkspace(c.notebook(), c.id(), c.edition(), c.profile()) > 0) {
                progress.accept("已收录主笔取得的 PDF，继续核对出处和版本");
            }
            return new Acquisition(c, lookup, current, progress).run(index, answer);
        } catch (InterruptedException cancelled) {
            if (Thread.currentThread().isInterrupted() || current.getAsBoolean()) throw cancelled;
        } catch (IOException | SecurityException unavailable) {
            // A missing registration follows the regular audit path.
            progress.accept("未能自动取得全部公开原文，继续核对已有资料");
        }
        return Map.of();
    }

    private static final class Acquisition {
        private final Context c;
        private final ResearchPilot.Preprints lookup;
        private final BooleanSupplier current;
        private final Consumer<String> progress;
        private final Set<Work> obtained = ConcurrentHashMap.newKeySet();
        private final Map<String, Missing> absent = new ConcurrentHashMap<>();

        Acquisition(Context c, ResearchPilot.Preprints lookup, BooleanSupplier current, Consumer<String> progress) {
            this.c = c;
            this.lookup = lookup;
            this.current = current;
            this.progress = progress;
        }

        Map<String, Missing> run(ReferenceStageInventory index, Stage.Answer answer)
                throws IOException, InterruptedException {
            var sites = ReferenceSourceCandidates.sites(index, answer);
            for (int i = 0; i < index.works().size(); i++) {
                if (!PublicPreprint.supports(index.origins().get(i))) {
                    absent.put(index.works().get(i).id(), Missing.OTHER_SITE);
                }
            }
            try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
                var tasks = new ExecutorCompletionService<Void>(workers);
                try {
                    for (var site : sites.values()) tasks.submit(() -> {
                        for (var candidate : site) fetch(candidate);
                        return null;
                    });
                    for (int i = 0; i < sites.size(); i++) tasks.take().get();
                } catch (ExecutionException failed) {
                    switch (failed.getCause()) {
                        case InterruptedException cancelled -> throw cancelled;
                        case IOException unavailable -> throw unavailable;
                        case RuntimeException unexpected -> throw unexpected;
                        case Error error -> throw error;
                        default -> throw new IOException();
                    }
                } finally {
                    workers.shutdownNow();
                }
            }
            obtained.forEach(work -> absent.remove(work.id()));
            return current.getAsBoolean() ? Map.copyOf(absent) : Map.of();
        }

        private synchronized void report(String message) {
            progress.accept(message);
        }

        private void check() throws IOException, InterruptedException {
            if (Thread.currentThread().isInterrupted() || !current.getAsBoolean()) throw new InterruptedException();
            c.ensureCurrent();
        }

        private boolean eligible(Work work, String address) throws IOException {
            return !obtained.contains(work) && SourceDesk.canRegisterPublic(c.notebook(), c.id(), c.edition(),
                    c.profile(), work.origin(), address);
        }

        private void fetch(ReferenceSourceCandidates candidate) throws IOException, InterruptedException {
            check();
            String address = candidate.address();
            var targets = new ArrayList<Work>();
            for (var work : candidate.works()) {
                if (eligible(work, address)) targets.add(work);
            }
            if (targets.isEmpty()) return;
            report("正在从 " + PublicPreprint.provider(address) + " 获取 " + targets.getFirst().id() + " 的公开原文");
            check();
            // A source can be withdrawn during the progress notification without pausing the run.
            for (var iterator = targets.iterator(); iterator.hasNext();) {
                if (!eligible(iterator.next(), address)) iterator.remove();
            }
            BooleanSupplier needed = () -> !obtained.containsAll(targets) && current.getAsBoolean();
            if (!needed.getAsBoolean()) return;
            PublicPreprint file = null;
            Missing failure;
            try {
                file = lookup.fetch(address, needed).orElse(null);
                failure = file == null ? Missing.FETCH : Missing.DOCUMENT;
            } catch (IOException unavailable) {
                failure = Missing.from(unavailable);
                if (needed.getAsBoolean()) {
                    String measurement = unavailable instanceof PublicPreprint.FetchException transfer
                            && (transfer.transferredBytes() > 0 || transfer.elapsedMillis() > 0)
                            ? "（已接收 " + transfer.transferredBytes() + " 字节，用时 " + transfer.elapsedMillis() + " 毫秒）"
                            : "";
                    report(targets.getFirst().id() + " " + failure.detail + measurement);
                }
            } catch (InterruptedException cancelled) {
                // A verified copy on another site can retire this particular download.
                if (obtained.containsAll(targets) && !Thread.currentThread().isInterrupted()) return;
                throw cancelled;
            }
            for (var work : targets) {
                check();
                if (obtained.contains(work)) continue;
                if (file != null && SourceDesk.registerPublic(c.notebook(), c.id(), c.edition(), c.profile(),
                        work.origin(), address, file)) {
                    obtained.add(work);
                    report("已登记 " + work.id() + " 的公开原文，继续核对引用");
                } else if (eligible(work, address)) {
                    // A rejected mirror is a lead to pursue, never proof of the cited version.
                    if (address.equals(work.origin())) absent.put(work.id(), failure);
                    else absent.putIfAbsent(work.id(), failure);
                }
            }
        }
    }

    // Printed page numbers, ranges and prose are not evidence of a physical PDF page.
    static int physicalPage(String locator) {
        if (locator == null) return 0;
        var match = PDF_PAGE.matcher(locator.strip());
        return match.matches() ? pageNumber(match.group(1)) : 0;
    }

    private static int pageNumber(String digits) {
        try {
            return Integer.parseInt(digits);
        } catch (NumberFormatException overflow) {
            // An explicit impossible page must fail the match, even if the quotation exists elsewhere.
            return -1;
        }
    }

    static final class OutsideRegistration extends IOException {
        private static final long serialVersionUID = 1L;
        private final String guidance;

        OutsideRegistration(String id, int page) {
            super(id + " 缺原文");
            guidance = id + " 指定的 PDF 第 " + page + OUTSIDE;
        }
    }

    private static String reason(Availability state) {
        return switch (state) {
            case MISSING -> "的来源尚未在本版登记，请登记原文 PDF、公开出处、版本和页码。";
            case STALE -> "的来源记录或原件已失效，请核对并重新登记原文 PDF 和页码。";
            case UNAUTHORIZED -> "的来源不可访问，请核对公开 HTTPS 地址或 DOI 和本机文件读取权限。";
            case NO_TEXT -> "的来源在登记页缺少可核对的文字，请登记有文字层的 PDF 和对应页码。";
            case AMBIGUOUS -> "的来源对应多个文件或版本，请核对并保留与本版引用一致的原件。";
            case READY -> "";
        };
    }

    static boolean automatic(String text) {
        if (text == null) return false;
        int split = text.indexOf(' ');
        if (split < 0 || !IDS.matcher(text.substring(0, split)).matches()) return false;
        String detail = text.substring(split + 1);
        for (var missing : Missing.values()) if (detail.equals(missing.detail)) return true;
        return false;
    }

    static boolean guidance(String text) {
        if (automatic(text)) return true;
        if (text == null) return false;
        var page = PAGE_GAP.matcher(text);
        if (page.matches()) return pageNumber(page.group(1)) > 0;
        int split = text.indexOf(' ');
        if (split < 0 || !IDS.matcher(text.substring(0, split)).matches()) return false;
        String detail = text.substring(split + 1);
        for (var state : Availability.values()) {
            if (state != Availability.READY && detail.equals(reason(state))) return true;
        }
        return false;
    }

    /** Only consulted after an unsuccessful audit, so valid searches need no extra PDF read. */
    static List<String> gaps(Context c, ReferenceStageInventory index) throws IOException {
        return gaps(c, index, null);
    }

    static List<String> gaps(Context c, ReferenceStageInventory index, IOException failure) throws IOException {
        return diagnose(c, index, failure, Map.of()).messages();
    }

    record Diagnosis(List<String> messages, boolean automatic) { }

    static Diagnosis diagnose(Context c, ReferenceStageInventory index, IOException failure,
                              Map<String, Missing> absent) throws IOException {
        var byCause = new EnumMap<Availability, StringJoiner>(Availability.class);
        var repairable = new EnumMap<Missing, StringJoiner>(Missing.class);
        boolean needsPlayer = failure instanceof OutsideRegistration;
        var gaps = new ArrayList<String>();
        if (failure instanceof OutsideRegistration outside) {
            gaps.add(outside.getMessage());
            gaps.add(outside.guidance);
        }
        for (int i = 0; i < index.works().size(); i++) {
            var state = SourceDesk.probe(c.notebook(), c.id(), c.edition(), c.profile(), index.origins().get(i));
            if (state == Availability.READY) continue;
            String id = index.works().get(i).id();
            if (gaps.isEmpty()) gaps.add(id + " 缺原文");
            byCause.computeIfAbsent(state, unused -> new StringJoiner("、")).add(id);
            Missing reason = absent.get(id);
            if ((state == Availability.MISSING || state == Availability.STALE) && reason != null) {
                repairable.computeIfAbsent(reason, unused -> new StringJoiner("、")).add(id);
            } else needsPlayer = true;
        }
        // An unavailable site is a research problem. A revoked source, out-of-scope page,
        // failed local write, or conflicting registration still needs the player's attention.
        if (!needsPlayer && !repairable.isEmpty()) {
            var advice = new ArrayList<String>();
            repairable.forEach((reason, ids) -> advice.add(ids + " " + reason.detail));
            return new Diagnosis(List.copyOf(advice), true);
        }
        if (!gaps.isEmpty()) {
            byCause.forEach((state, ids) -> gaps.add(ids + " " + reason(state)));
            gaps.add("请在「研究记录 → 研究助手 → 资料档案 → 登记资料」核对本版，补齐后再继续研究。");
        }
        return new Diagnosis(List.copyOf(gaps), false);
    }
}
