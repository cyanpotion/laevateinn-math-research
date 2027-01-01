package com.xenoamess.cyan_potion.laevateinn.preprints;

import static com.xenoamess.cyan_potion.laevateinn.ReportText.reportText;

import com.xenoamess.cyan_potion.laevateinn.publication.PublicationJournal;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Site;
import com.xenoamess.cyan_potion.laevateinn.zenodo.ZenodoClient.Stage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Describes the last durable observation without creating a release or contacting either site. */
final class ReleaseHistory {
    private static final String EMPTY = "未找到本版的本机发布记录。请先核对站点上的草稿与公开记录。";
    private static final String CONFLICT = "无法核对发布记录。请检查原账号、PDF 和本机日志，勿重复提交。";

    private ReleaseHistory() { }

    static String report(Path profile, String paperId, int edition, String sha256, String account, Site site)
            throws IOException {
        if (site == null) return reportText("请选择 Zenodo 站点，再核对本机发布记录。");
        String label = site == Site.SANDBOX ? reportText("Zenodo 沙盒（仅测试）") : reportText("Zenodo 正式站");
        String prefix = label + reportText(" · 本机发布记录\n");
        if (account == null || account.isBlank()) {
            return prefix + reportText("请填写原账号的本地标识以核对发布进度，切勿填写令牌。");
        }
        if (edition < 1) return prefix + reportText("请先选择已保存的稿件版本。");
        Path directory = profile.resolve("publications");
        try {
            // The writer's constructor creates its directory. Never open an absent directory for preview.
            if (Files.notExists(directory, NOFOLLOW_LINKS)) return prefix + EMPTY;
            if (!Files.isDirectory(profile, NOFOLLOW_LINKS) || !Files.isDirectory(directory, NOFOLLOW_LINKS)
                    || !profile.toRealPath().equals(directory.toRealPath().getParent())) return prefix + CONFLICT;
            var journal = new PublicationJournal(directory, account, site, paperId, "v" + edition, sha256);
            var history = journal.history();
            if (history.isEmpty()) return prefix + EMPTY;

            var last = history.getLast();
            var receipt = last.receipt();
            String id = receipt.depositId() > 0 ? reportText(" · 编号 ") + receipt.depositId() : "";
            String state = switch (receipt.stage()) {
                case CREATE_REJECTED -> reportText("本站拒绝创建草稿。请为原账号更正令牌和写入权限。仅最新版可重新核对并授权。");
                case CREATING -> reportText("草稿创建结果未知。请先在原账号查找草稿，勿重复创建。");
                case DRAFT -> reportText("已有远端草稿编号，尚未确认公开。请核对草稿和文件，上传结果仍需确认。");
                case UPLOADED -> reportText("已收到上传回执。请回读远端草稿中的文件和元数据，尚未核实公开状态。");
                case PUBLISHING -> reportText("发布结果未知。请只查询原编号的公开记录，勿重新发布。");
                case PENDING -> reportText("发布请求已受理，等待公开记录和 DOI 核验。请只查询原记录。");
                case VERIFIED -> (site == Site.SANDBOX ? reportText("沙盒测试记录，不计入正式预印本。") : reportText("正式站公开预印本记录。"))
                        + reportText("本机曾核验该版本，本次未联网复核。\n版本 DOI ") + receipt.doi()
                        + (receipt.conceptDoi().isEmpty() ? "" : reportText("\n系列 DOI ") + receipt.conceptDoi())
                        + "\n" + receipt.publicUrl();
            };
            if (receipt.stage() != Stage.VERIFIED && receipt.stage() != Stage.CREATE_REJECTED) {
                state = reportText("待复核 · ") + state
                        + reportText("\n请在本版报告上方点「发布核对」，历史版点「只读核对」。按「只读恢复」窗口提示仅查询原记录。");
            }
            return prefix + last.recordedAt() + id + "\n" + state;
        } catch (IOException | IllegalArgumentException | SecurityException ex) {
            return prefix + CONFLICT;
        }
    }
}
