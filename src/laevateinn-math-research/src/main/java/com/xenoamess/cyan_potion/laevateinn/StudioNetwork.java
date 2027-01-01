package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.network.NetworkCheck;
import java.awt.Color;
import java.io.IOException;

/** The profile owns the route. Opening this view always stays offline. */
final class StudioNetwork {
    private static final Color INK = new Color(0x143E37);
    private static final Color HONEY = new Color(0x945F20);
    private static final String EXAMPLE = "127.0.0.1:10808";
    private String result = "";

    void paint(StudioCanvas c, ResearchSession s) {
        c.title(c.tr("ui.network.proxy"), 77, 159, 36, INK);
        c.button("network_back", c.tr("ui.executionPage.settings"), 655, 120, 163, 45, false, false);
        c.text(c.tr("ui.network.signInToChatgptAccess"), 81, 204, 19, HONEY);
        var proxy = s.network;
        String setting = proxy.setting();
        boolean system = setting.equals("系统"), direct = setting.equals("直连");
        boolean damaged = proxy.damaged();
        boolean busy = !s.progress.isEmpty();
        if (!busy && !s.researchInProgress()) {
            c.button("network_system", c.tr("caption.network.system2"), 80, 232, 230, 54, system && !damaged, true);
            c.button("network_direct", c.tr("caption.network.direct"), 333, 232, 230, 54, direct && !damaged, true);
            c.button("network_manual", c.tr("ui.network.manual"), 586, 232, 230, 54, !system && !direct && !damaged, true);
        } else {
            c.text(c.tr("ui.network.theRequestIsInProgress"), 82, 264, 20, INK);
        }
        String active = damaged ? c.tr("ui.network.connectionIsDamagedPleaseSelect")
                : system ? c.tr("ui.network.followTheSystemProxySettings") : direct ? c.tr("ui.network.directConnectionNoProxyRequired")
                : c.tr("ui.network.manualHttpProxyIsEnabled");
        c.title(c.tr("ui.network.currently") + active, 82, 341, 21, INK);
        c.lines(c.tr("ui.network.forManualConfigurationOnlyHost") + EXAMPLE
                + c.tr("ui.network.pleaseUseATrustedHttp"),
                82, 388, 724, 19, 3, INK);
        c.g.setColor(new Color(0xC8AC78));
        c.g.drawLine(81, 461, 814, 461);
        c.title(c.tr("ui.network.connectionCheck"), 81, 512, 25, INK);
        if (!busy && !damaged) c.button("network_test", c.tr("ui.network.testConnection"), 642, 476, 175, 47, true, true);
        c.lines(c.tr("ui.network.itOnlyReadsThePublicly"),
                82, 554, 723, 18, 2, INK);
        c.lines(c.caption(checkStatus(s)), 82, 620, 720, 19, 2, HONEY);
        c.text(c.tr("ui.network.browsersUseTheirOwnNetwork"), 82, 698, 17, INK);
    }

    String checkStatus(ResearchSession s) {
        return s.network.damaged() ? "已暂停连接。" : result.isEmpty() ? "尚未测试当前连接。" : result;
    }

    void checked(ResearchSession s, String report) {
        result = report;
        if (s.screen == ResearchSession.Screen.NETWORK) s.message = report;
    }

    void press(ResearchSession s, String id) {
        if (s.screen != ResearchSession.Screen.NETWORK || !s.progress.isEmpty()) throw new IllegalStateException();
        switch (id) {
            case "network_test" -> {
                if (s.network.damaged()) throw new IllegalStateException();
                result = "";
                s.async("正在核对 OpenAI 的公开登录配置和公钥…", () -> {
                    String report = NetworkCheck.run(s.network);
                    return () -> checked(s, report);
                });
            }
            case "network_system" -> save(s, "系统");
            case "network_direct" -> save(s, "直连");
            case "network_manual" -> {
                String before = s.network.setting();
                s.edit("HTTP 代理  ·  主机:端口  ·  不要填写账号、密码或令牌",
                        before.contains(":") ? before : EXAMPLE, value -> {
                            if (!s.network.setting().equals(before)) {
                                s.message = "连接方式已变，请重新打开手动设置。";
                                return;
                            }
                            if (!value.contains(":")) {
                                s.message = "请填写代理的主机和端口，例如 " + EXAMPLE + "。";
                                return;
                            }
                            save(s, value.strip());
                        });
            }
            default -> throw new IllegalArgumentException();
        }
    }

    private static String mode(String setting) {
        return switch (setting) {
            case "系统" -> "跟随系统";
            case "直连" -> "直接连接";
            default -> "手动 HTTP 代理";
        };
    }

    private void save(ResearchSession s, String value) {
        if (s.researchInProgress() || !s.progress.isEmpty()) {
            s.message = "请先暂停研究并等待请求结束，连接方式未更改。";
            return;
        }
        String previous = s.network.damaged() ? null : s.network.setting();
        try {
            s.network.save(value);
            result = "";
            s.message = "已保存「" + mode(s.network.setting()) + "」，下一次请求生效。可以先测试连接。";
        } catch (IllegalArgumentException invalid) {
            s.message = "未保存。请填写主机:端口，端口为 1 至 65535，不要带凭据或路径。";
        } catch (IOException failure) {
            // A conflicting write reloads the effective route even though this edit failed.
            if (s.network.damaged()) {
                result = "";
                s.message = "未保存。网络设置不可用，请检查玩家档案后重新选择。";
            } else if (!s.network.setting().equals(previous)) {
                result = "";
                s.message = "本次选择未保存。已重新读取设置，当前为「" + mode(s.network.setting()) + "」。请重新测试连接。";
            } else {
                s.message = "未保存。请核对输入、档案权限及其他窗口中的更改。";
            }
        }
    }
}
