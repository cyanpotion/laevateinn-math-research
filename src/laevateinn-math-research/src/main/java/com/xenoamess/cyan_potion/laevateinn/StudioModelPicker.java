package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.ResearchSession.ModelChoice;
import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;

import java.util.List;

/** A list index belongs to the visible catalog and login, never to a refreshed one. */
final class StudioModelPicker {
    private StudioModelPicker() { }

    static List<String> efforts(Model model) {
        return model.efforts().isEmpty() ? List.of("xhigh", "high", "medium", "low") : model.efforts();
    }

    static ModelChoice model(Model entry, String currentEffort) {
        var levels = efforts(entry);
        return new ModelChoice(entry.slug(), levels.contains(currentEffort) ? currentEffort
                : levels.contains("xhigh") ? "xhigh" : levels.getFirst());
    }

    static void open(ResearchSession s, StudioCanvas.Control anchor, boolean chat, boolean models) {
        var catalog = List.copyOf(s.advisor.listModels());
        var owner = s.advisor.selectedAccount();
        var login = s.advisor.profiles().stream().filter(p -> p.selected()).findFirst().orElse(null);
        if (catalog.isEmpty() || login == null) {
            notice(s, chat, "模型目录为空，请到研究设置刷新模型。");
            return;
        }
        int thread = s.chat.dialogue.current();
        String name = chat ? s.chat.modelLabel(s) : s.advisor.model();
        String effort = chat ? s.chat.effortLabel(s) : s.advisor.effort();
        var entry = catalog.stream().filter(m -> m.slug().equals(name)).findFirst().orElse(null);
        if (!models && entry == null) {
            notice(s, chat, "请先从当前账号的列表中选择模型。");
            return;
        }
        var labels = models ? catalog.stream().map(Model::slug).toList() : efforts(entry);
        String title = (chat ? "本段对话" : "默认") + (models ? "模型" : "推理强度");
        s.picker.open(title, labels, labels.indexOf(models ? name : effort),
                anchor.x(), anchor.y(), anchor.w(), anchor.h(), index -> {
            var now = s.advisor.profiles().stream().filter(p -> p.selected()).findFirst().orElse(null);
            if (now == null || !owner.equals(s.advisor.selectedAccount()) || !StudioAccountActions.sameProfile(login, now)
                    || !catalog.equals(s.advisor.listModels()) || s.chatOpen() != chat
                    || chat && s.chat.dialogue.current() != thread) {
                notice(s, chat, "账号、模型目录或对话已改变，请重新选择。");
                return;
            }
            var choice = models ? model(catalog.get(index), effort) : new ModelChoice(name, labels.get(index));
            if (chat) {
                s.chat.dialogue.choice(new Advisor.Choice(choice.slug(), choice.effort()), true);
                s.chat.hint = s.chat.busy() ? "下一条消息将使用新选择。" : "仅更改本段对话。";
            } else if (s.models.allowDefault(s, choice)) {
                s.advisor.select(choice.slug(), choice.effort());
                s.message = "默认选择已更新。已有对话保留各自的设置。";
            }
        });
    }

    private static void notice(ResearchSession s, boolean chat, String text) {
        if (chat) s.chat.hint = text;
        else s.message = text;
    }
}
