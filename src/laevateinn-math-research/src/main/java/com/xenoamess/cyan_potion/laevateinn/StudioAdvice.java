package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor;
import com.xenoamess.cyan_potion.laevateinn.orchestration.ResearchInstructions.Message;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchAgent;
import com.xenoamess.cyan_potion.laevateinn.researchagent.ResearchPrompt;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/** Discussions never browse. Opening and journal advice require public sources. */
final class StudioAdvice {
    private StudioAdvice() {}

    static String directDiscussion(Advisor advisor, UUID owner, ResearchPrompt prompt, String content,
                                   Consumer<String> delta) throws IOException, InterruptedException {
        var request = new Message(prompt.instructions(), content);
        var answer = advisor.executeMeteredRound(owner, request, false, delta, null, Duration.ofMinutes(30));
        return checked(prompt, answer.text(), answer.searchSources());
    }

    static String viaCodex(ResearchPrompt prompt, String content, boolean search, ResearchAgent agent,
                           Consumer<String> delta) throws IOException, InterruptedException {
        String instructions = prompt.instructions() + (search
                ? "\n检索后须用 open_page 或 find_in_page 实际核对引用页面，再给出答复。" : "");
        var answer = agent.executeMeteredRound(new Message(instructions, content), Duration.ofMinutes(30), delta);
        if (search && answer.searchSources().isEmpty()) {
            throw new StudioConsent.Unavailable("没有收到本轮网页核验记录，回复仅供预览。");
        }
        return checked(prompt, answer.text(), answer.searchSources());
    }

    private static String checked(ResearchPrompt prompt, String answer, List<String> sources) throws IOException {
        if (Advisor.unfinishedDraft(answer)) {
            throw new StudioConsent.Unavailable("草稿缺少结束标记，本轮片段只供预览。");
        }
        return prompt.proposal(answer, sources);
    }
}
