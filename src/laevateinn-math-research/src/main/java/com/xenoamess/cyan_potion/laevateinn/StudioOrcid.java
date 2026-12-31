package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.identity.OrcidPublicRecord;

import java.io.IOException;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.function.BiConsumer;

/** One editor owns one pending request. Workers only see the public iD, never the card. */
final class StudioOrcid {
    @FunctionalInterface
    interface Lookup {
        OrcidPublicRecord fetch(String id) throws IOException, InterruptedException;
    }

    private final Lookup lookup;
    private final Callable<String> open;
    private final boolean configured;
    private final Set<String> auto = new HashSet<>();
    private final Set<String> edited = new HashSet<>();
    private FutureTask<OrcidPublicRecord> names;
    private FutureTask<String> browser;
    private String hint = "";

    StudioOrcid() {
        this(OrcidPublicRecord::fetch, OrcidSignIn::open, OrcidSignIn.configured());
    }

    StudioOrcid(Lookup lookup, Callable<String> open, boolean configured) {
        this.lookup = lookup;
        this.open = open;
        this.configured = configured;
    }

    String label() {
        if (browser != null) return configured ? "取消登录" : "正在打开…";
        return configured ? "登录 ORCID" : "打开 ORCID";
    }

    String hint() {
        if (browser != null) return configured ? "请在浏览器中登录并授权。也可以取消后手填编号。" : "正在打开 ORCID 官网…";
        if (names != null) return "正在向 ORCID 查询公开姓名。你仍可手填或直接保存。";
        if (!hint.isEmpty()) return hint;
        return "输入编号或粘贴个人主页链接，自动查询 ORCID 公开姓名。";
    }

    void reset() {
        cancel();
        auto.clear();
        edited.clear();
        hint = "";
    }

    private void cancel() {
        if (names != null) names.cancel(true);
        if (browser != null) browser.cancel(true);
        browser = null;
        names = null;
    }

    void browse() {
        if (browser != null) {
            if (configured) {
                cancel();
                hint = "已取消登录，可直接填写 ORCID。";
            }
            return;
        }
        if (configured) cancel();
        browser = new FutureTask<>(open);
        Thread.startVirtualThread(browser);
    }

    void changed(String key, String value, BiConsumer<String, String> write) {
        auto.remove(key);
        if (!key.equals("ORCID")) {
            edited.add(key);
            return;
        }
        cancel();
        lookup(value, write);
    }

    private void lookup(String value, BiConsumer<String, String> write) {
        for (var key : auto) write.accept(key, "");
        auto.clear();
        hint = "";
        String id = OrcidPublicRecord.normalize(value);
        if (id.isEmpty()) {
            if (value.length() >= 16) hint = "请核对 ORCID 编号及最后一位校验字符。";
            return;
        }
        if (!value.equals(id)) write.accept("ORCID", id);
        var fetch = lookup;
        names = new FutureTask<>(() -> {
            Thread.sleep(400);
            return fetch.fetch(id);
        });
        Thread.startVirtualThread(names);
    }

    /** Apply only the current request on the game thread, even if a cancelled worker returns later. */
    boolean tick(StudioIdentityFields fields, BiConsumer<String, String> write) {
        if (browser != null && browser.isDone()) {
            var completed = browser;
            browser = null;
            if (completed.state() != FutureTask.State.SUCCESS) {
                hint = configured ? "未完成登录，请重试或直接填写编号。" : "无法打开浏览器。请访问 orcid.org 并复制编号。";
            } else if (configured && !completed.resultNow().isEmpty()) {
                var id = completed.resultNow();
                write.accept("ORCID", id);
                lookup(id, write);
            } else {
                hint = configured ? "登录已取消。" : "在官网登录后，复制编号或个人主页链接，粘贴到上方。";
            }
            return true;
        }
        if (names == null || !names.isDone()) return false;
        var completed = names;
        names = null;
        if (completed.state() != FutureTask.State.SUCCESS) {
            hint = "未能读取公开姓名。可手填姓名，或清空编号后再粘贴。";
            return true;
        }
        var record = completed.resultNow();
        fill("名", record.given(), write);
        fill("姓", record.family(), write);
        if (fields.get("英文署名").isBlank() && !edited.contains("名") && !edited.contains("姓")) {
            String byline = record.credit().isEmpty()
                    ? (record.given() + " " + record.family()).strip() : record.credit();
            if (byline.length() <= 4096) fill("英文署名", byline, write);
        }
        if (record.given().isEmpty() && record.family().isEmpty() && record.credit().isEmpty()) {
            hint = "此 ORCID 没有公开姓名，请手动填写。";
        } else {
            hint = auto.isEmpty() ? "已保留你手动填写的姓名，请核对后保存。" : "已根据 ORCID 补全公开资料，请核对姓名和署名顺序。";
        }
        return true;
    }

    private void fill(String key, String value, BiConsumer<String, String> write) {
        if (value.isEmpty() || edited.contains(key)) return;
        write.accept(key, value);
        auto.add(key);
    }
}
