package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.migration.CollectionMigration;
import com.xenoamess.cyan_potion.laevateinn.window.DesktopPaths;

import java.io.IOException;
import java.nio.file.Path;

/** A verified local copy and a subsequent switch are independent, user-confirmed actions. */
final class StudioTransfer {
    private StudioTransfer() { }

    static void request(ResearchSession room, Path home, Path profile) {
        Path source = room.collection;
        if (!idle(room, source)) return;
        room.edit("复制论文库 · 填入尚不存在的新目录绝对路径", "", input -> {
            Path target = Path.of(input.strip());
            if (!idle(room, source)) return;
            DesktopPaths.checkCollection(home, profile, target);
            room.async("只读核对论文库、Git 历史和目标空间…", () -> {
                CollectionMigration.Preview preview;
                try {
                    preview = CollectionMigration.preview(source, target, profile);
                } catch (IOException failure) {
                    return () -> room.message = failure.getMessage();
                }
                return () -> {
                    if (!idle(room, source)) return;
                    String prompt = preview.report() + "\n\n原库　" + source + "\n新库　" + target
                            + "\n\n确认后复制以上材料。原目录保持不变。";
                    room.edit("核对后复制到本机新目录", prompt, answer -> {
                        if (!idle(room, source) || !answer.equals(prompt)) return;
                        DesktopPaths.checkCollection(home, profile, target);
                        copy(room, source, target, preview);
                    });
                };
            });
        });
    }

    private static void copy(ResearchSession room, Path source, Path target, CollectionMigration.Preview preview) {
        room.async("复制本机文件并核对各版论文和 Git 历史…", () -> {
            CollectionMigration.Verified copy;
            try {
                copy = preview.copy();
            } catch (IOException failure) {
                return () -> room.message = failure.getMessage();
            }
            return () -> {
                room.message = "副本已核对。当前仍使用原库。";
                if (!idle(room, source)) return;
                String prompt = copy.report() + "\n\n新库　" + target
                        + "\n\n原样确认后改用新库，并尝试带上阅读位置。取消则保留原设置。";
                room.edit("切换到新论文库 · 不删除原库", prompt, answer -> {
                    if (!answer.equals(prompt) || !idle(room, source)) return;
                    room.async("切换前重新核对原库和副本…", () -> {
                        Path verified;
                        try {
                            verified = copy.verifyForSwitch();
                        } catch (IOException failure) {
                            return () -> room.message = failure.getMessage();
                        }
                        return () -> {
                            if (!idle(room, source)) return;
                            try {
                                room.switchCollection(verified, true);
                            } catch (IOException | RuntimeException failed) {
                                room.message = "未能确认切换结果。请在设置中核对论文目录，两个库均已保留。";
                            }
                        };
                    });
                });
            };
        });
    }

    private static boolean idle(ResearchSession room, Path source) {
        if (room.screen != ResearchSession.Screen.SETTINGS || !source.equals(room.collection)) return false;
        if (!room.researchInProgress()) return true;
        room.message = "请先暂停各篇研究，等待在途操作结束后再复制。";
        return false;
    }
}
