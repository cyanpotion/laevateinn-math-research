package com.xenoamess.cyan_potion.laevateinn.advisor;

import com.xenoamess.cyan_potion.laevateinn.accounts.ChatGptAccounts;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.auth.ChatGptAuth.Account;
import com.xenoamess.cyan_potion.laevateinn.identity.IdentityBook;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

class AccountConsentTest {
    private record Sent(UUID owner, String model, String effort, String input) {}

    @Test void rejectedResearchNeverFollowsANewBylineModelOrRegistration(@TempDir Path home) throws Exception {
        Path publicRules = Files.createDirectory(home.resolve("math_research_public"));
        Files.writeString(publicRules.resolve("rules.json"), """
                {"format":1,"name":"math_research_public","common":["common.md"],"steps":{"1":["paper.md"]}}
                """);
        Files.writeString(publicRules.resolve("common.md"), "Public rule");
        Files.writeString(publicRules.resolve("paper.md"), "Study the stated question.");
        var cards = new IdentityBook(home);
        cards.save("别名=甲\n英文署名=Original Writer\n邮箱=original@example.invalid");
        var old = cards.bind("paper", 1, "作者=甲|邮箱");
        var accounts = SyntheticAccounts.open(home);
        var sent = new ArrayList<Sent>();
        try (var advisor = new Advisor(home, accounts, id -> new Offline(accounts, id, sent))) {
            UUID first = advisor.addAccount("甲");
            UUID second = advisor.addAccount("乙");
            advisor.login(first);
            advisor.login(second);
            advisor.selectAccount(first);
            advisor.select("model-a", "high");
            String once = "old material\n" + old.preview();
            assertThrows(Advisor.Notice.class, () -> advisor.research(first, 1, once, text -> {}));

            cards.save("新建空卡=乙");
            cards.save(cards.template().replace("英文署名=", "英文署名=Next Writer"));
            assertTrue(cards.bind("paper", 2, "作者=乙").preview().contains("Next Writer"));
            advisor.select("model-b", "xhigh");
            assertEquals(List.of(new Sent(first, "model-a", "high", once)), sent);
            advisor.research(first, 1, "second edition without byline", text -> {});
            advisor.selectAccount(second);
            advisor.select("model-b", "xhigh");
            assertThrows(Advisor.Notice.class, () -> advisor.research(first, 1, once, text -> {}));
            advisor.research(second, 1, "fresh selection", text -> {});
            assertEquals(List.of(new Sent(first, "model-a", "high", once),
                    new Sent(first, "model-b", "xhigh", "second edition without byline"),
                    new Sent(second, "model-b", "xhigh", "fresh selection")), sent);
        }
    }

    private record Offline(ChatGptAccounts accounts, UUID owner, List<Sent> sent) implements AdvisorService {
        @Override public Optional<Account> account() {
            return accounts.profiles().stream().filter(p -> p.id().equals(owner)).findFirst()
                    .flatMap(ChatGptAccounts.Profile::identity);
        }
        @Override public void login() throws IOException, InterruptedException { accounts.login(owner); }
        @Override public boolean logout() { return owner == null || accounts.logout(owner); }
        @Override public void close() {}
        @Override public List<Model> models() {
            return List.of(new Model("model-a", "A", List.of("high")), new Model("model-b", "B", List.of("xhigh")));
        }
        @Override public String reply(String slug, String effort, String instructions, String input,
                boolean search, Consumer<String> delta) throws IOException {
            for (String privateText : List.of("old material", "Original Writer", "Next Writer", "original@example.invalid")) {
                assertFalse(instructions.contains(privateText));
            }
            sent.add(new Sent(owner, slug, effort, input));
            if (sent.size() == 1) ResponsesClient.latestAstra(List.of()); // Local model refusal.
            return "本轮已收到。";
        }
    }
}
