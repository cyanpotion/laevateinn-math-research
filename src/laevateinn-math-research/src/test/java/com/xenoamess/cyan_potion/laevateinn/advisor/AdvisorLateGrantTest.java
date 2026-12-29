package com.xenoamess.cyan_potion.laevateinn.advisor;

import com.sun.net.httpserver.HttpServer;
import com.xenoamess.cyan_potion.laevateinn.accounts.SyntheticAccounts;
import com.xenoamess.cyan_potion.laevateinn.inference.LoopbackResponses;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponseActivity;
import com.xenoamess.cyan_potion.laevateinn.inference.ResponsesClient.Model;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(20)
class AdvisorLateGrantTest {
    @ParameterizedTest
    @ValueSource(strings = {"models", "responses"})
    void switchingAwayAndBackCannotAdoptAnEarlierSuccessfulResponse(String route, @TempDir Path home)
            throws Exception {
        var accounts = SyntheticAccounts.open(home);
        var owner = accounts.add("A");
        var other = accounts.add("B");
        accounts.login(owner);
        accounts.login(other);
        var calls = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/" + route, exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                if (calls.incrementAndGet() == 1) {
                    accounts.select(other);
                    accounts.select(owner);
                }
                String data = route.equals("models") ? """
                        {"models":[{"slug":"checked","display_name":"Checked","visibility":"list"}]}
                        """ : """
                        data: {"type":"response.output_text.delta","delta":"sample"}

                        data: {"type":"response.completed","response":{"status":"completed","output":[{"type":"message","role":"assistant","status":"completed","content":[{"type":"output_text","text":"sample"}]}]}}

                        """;
                byte[] bytes = data.getBytes(UTF_8);
                exchange.getResponseHeaders().set("x-request-id", "req_route_" + calls.get());
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        try (var client = LoopbackResponses.open(server.getAddress().getPort());
             var advisor = new Advisor(home, accounts, id -> new AdvisorService.Registered(accounts, id, client))) {
            assertTrue(advisor.followPriority());
            long original = advisor.selectedGrantRevision();
            if (route.equals("models")) {
                assertThrows(Advisor.Notice.class, advisor::refreshModels);
                assertTrue(advisor.listModels().isEmpty());
                assertEquals("checked", advisor.refreshModels().getFirst().slug());
            } else {
                advisor.seedModels(accounts.profiles().getFirst(), List.of(new Model("test", "Test", List.of("high"))));
                advisor.select("test", "high");
                var stream = new ResponseActivity() {
                    final StringBuilder text = new StringBuilder();
                    boolean completed;
                    String receipt;
                    @Override public void accept(String value) { text.append(value); }
                    @Override public void activity(Phase phase) { if (phase == Phase.COMPLETED) completed = true; }
                    @Override public void receipt(Receipt value) { receipt = value.requestId(); }
                };
                assertAll(
                        () -> assertThrows(Advisor.Notice.class, () -> advisor.chat(owner, "old", stream)),
                        () -> assertEquals("", stream.text.toString()));
                assertTrue(stream.completed);
                stream.completed = false;
                assertEquals("req_route_1", stream.receipt);
                assertEquals("sample", advisor.chat(owner, "new", stream));
                assertTrue(stream.completed);
                assertEquals("req_route_2", stream.receipt);
                assertEquals("sample", stream.text.toString());
            }
            assertEquals(owner, advisor.selectedAccount().orElseThrow());
            assertNotEquals(original, advisor.selectedGrantRevision());
            assertEquals(2, calls.get());
        } finally {
            server.stop(0);
        }
    }
}
