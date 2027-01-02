package com.xenoamess.cyan_potion.laevateinn.codex;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(8)
class CodexDeviceLoginTest {
    private static final String ID = "87e6c42a-fdc8-4ac6-88ee-f59c01b4a3e7";
    private static final String EMPTY = """
            {"id":1,"result":{"requiresOpenaiAuth":true,"account":null}}
            """;
    private static final String START = """
            {"id":2,"result":{"type":"chatgptDeviceCode","loginId":"%s","verificationUrl":"https://auth.openai.com/codex/device","userCode":"TEST-12345"}}
            """.formatted(ID);
    private static final String DONE = """
            {"method":"account/login/completed","params":{"loginId":"%s","success":true,"error":null}}
            {"method":"account/updated","params":{"authMode":"chatgpt","planType":"plus"}}
            """.formatted(ID);
    private static final String READ = """
            {"id":3,"result":{"requiresOpenaiAuth":true,"userId":"private","account":{"type":"chatgpt","email":"alice@example.test","planType":"plus","workspaceName":"private"}}}
            """;
    private static final String CANCEL = """
            {"id":3,"result":{"status":"canceled"}}
            """;

    private static CodexStdio rpc(SyntheticCodexPipe wire) {
        return new CodexStdio(wire, Duration.ofSeconds(1));
    }

    @Test void confirmsMaskedAccountAfterClearingTheOneTimeCode() throws Exception {
        var codes = new ArrayList<CodexDeviceLogin.Code>();
        var login = new CodexDeviceLogin(codes::add, account -> {
            assertEquals(2, codes.size());
            assertNull(codes.getLast());
            assertEquals("a***@e***", account.maskedEmail());
            assertEquals("plus", account.planType());
            assertEquals("Codex account", account.toString());
            return true;
        });
        for (int attempt = 0; attempt < 2; attempt++) {
            codes.clear();
            try (var wire = new SyntheticCodexPipe(); var rpc = rpc(wire)) {
                wire.send(EMPTY + START + DONE + READ);
                login.login(rpc, () -> true, "Alice@example.test");
                assertTrue(rpc.connected());
                assertEquals("https://auth.openai.com/codex/device", codes.getFirst().verificationUrl());
                assertEquals("TEST-12345", codes.getFirst().userCode());
                assertEquals("Codex device login", codes.getFirst().toString());
                assertEquals("account/read", wire.sent(0).path("method").textValue());
                assertEquals("account/login/start", wire.sent(1).path("method").textValue());
                assertEquals(1, wire.sent(1).path("params").size());
                assertEquals("chatgptDeviceCode", wire.sent(1).at("/params/type").textValue());
                assertEquals("account/read", wire.sent(2).path("method").textValue());
                assertEquals(false, wire.sent(2).at("/params/refreshToken").booleanValue());
                wire.send("""
                        {"method":"account/updated","params":{"reason":"workspaceRoutingReady","authMode":"chatgpt"}}
                        {"id":4,"result":{}}
                        """);
                rpc.request("ping", null);
                wire.send("""
                        {"method":"account/updated","params":{"authMode":null}}
                        """);
                assertThrows(IOException.class, () -> rpc.request("ping", null));
                assertFalse(rpc.connected());
            }
        }
    }

    @Test void willNotReuseSubscriptionProviderPriorLoginOrUnverifiedAccount() throws Exception {
        var login = new CodexDeviceLogin(code -> fail("No prompt expected"), account -> fail());
        for (String initial : new String[]{EMPTY.replace("true", "false"), READ.replace("\"id\":3", "\"id\":1")}) {
            try (var wire = new SyntheticCodexPipe(); var rpc = rpc(wire)) {
                wire.send(initial);
                assertThrows(IOException.class, () -> login.login(rpc, () -> true));
                assertFalse(rpc.connected());
                assertThrows(IndexOutOfBoundsException.class, () -> wire.sent(1));
            }
        }
        for (String email : new String[]{null, "", "ChatGPT anonymous"}) {
            try (var wire = new SyntheticCodexPipe(); var rpc = rpc(wire)) {
                assertThrows(IOException.class, () -> login.login(rpc, () -> true, email));
                assertThrows(IndexOutOfBoundsException.class, () -> wire.sent(0));
            }
        }
    }

    @Test void rejectsForeignHostEmbeddedSecretsAndMalformedDeviceCodes() throws Exception {
        var login = new CodexDeviceLogin(code -> fail("Never display untrusted data"), account -> fail());
        for (String start : new String[]{START.replace("auth.openai.com", "auth.openai.com.private.invalid"),
                START.replace("/device", "/device?secret=private"), START.replace("TEST-12345", "private"),
                START.replace(ID, "private"), START.replace("chatgptDeviceCode", "chatgptAuthTokens")}) {
            try (var wire = new SyntheticCodexPipe(); var rpc = rpc(wire)) {
                wire.send(EMPTY + start + CANCEL);
                var failure = assertThrows(IOException.class, () -> login.login(rpc, () -> true));
                assertFalse(failure.toString().contains("private"));
                assertFalse(rpc.connected());
            }
        }
    }

    @Test void checksLoginIdNativeModeAndBoundEmailBeforeReleasingTheOperation() throws Exception {
        for (String tail : new String[]{DONE.replace(ID, "foreign") + CANCEL,
                DONE.replace("chatgpt", "chatgptAuthTokens"), DONE.replace("\"success\":true", "\"success\":false"),
                DONE + READ.replace("chatgpt", "apiKey"), DONE + READ.replace("alice", "other"),
                DONE + READ.replace("alice@example.test", "private")}) {
            var login = new CodexDeviceLogin(code -> {}, account -> fail("Account is unconfirmed"));
            try (var wire = new SyntheticCodexPipe(); var rpc = rpc(wire)) {
                wire.send(EMPTY + START + tail);
                assertThrows(IOException.class, () -> login.login(rpc, () -> true, "alice@example.test"));
                assertFalse(rpc.connected());
            }
        }
    }

    @Test void revokedWhileWaitingCancelsOnlyTheOriginalRequestAndClearsTheDisplay() throws Exception {
        var approved = new AtomicBoolean(true);
        var cleared = new AtomicBoolean();
        var login = new CodexDeviceLogin(code -> {
            if (code == null) cleared.set(true);
            else approved.set(false);
        }, account -> fail());
        try (var wire = new SyntheticCodexPipe(); var rpc = rpc(wire)) {
            wire.send(EMPTY + START + CANCEL);
            assertThrows(IOException.class, () -> login.login(rpc, approved::get));
            assertEquals("account/login/cancel", wire.sent(2).path("method").textValue());
            assertEquals(ID, wire.sent(2).at("/params/loginId").textValue());
            assertTrue(cleared.get());
            assertFalse(rpc.connected());
        }
    }

    @Test void interruptionRetiresPendingLoginWithoutWaitingForNetwork() throws Exception {
        var shown = new CountDownLatch(1);
        var cleared = new AtomicBoolean();
        var login = new CodexDeviceLogin(code -> {
            if (code == null) cleared.set(true);
            else shown.countDown();
        }, account -> fail());
        try (var wire = new SyntheticCodexPipe(); var rpc = rpc(wire)) {
            wire.send(EMPTY + START);
            var task = new FutureTask<Void>(() -> {
                login.login(rpc, () -> true);
                return null;
            });
            var worker = Thread.startVirtualThread(task);
            assertTrue(shown.await(3, TimeUnit.SECONDS));
            worker.interrupt();
            assertInstanceOf(InterruptedIOException.class, assertThrows(ExecutionException.class,
                    () -> task.get(3, TimeUnit.SECONDS)).getCause());
            assertTrue(cleared.get());
            assertFalse(rpc.connected());
        }
    }

    @Test void cancellationAfterConfirmationAndExplicitRejectionBothCloseNativeAccess() throws Exception {
        for (boolean confirm : new boolean[]{true, false}) {
            var approved = new AtomicBoolean(true);
            var login = new CodexDeviceLogin(code -> {}, account -> {
                if (confirm) approved.set(false);
                return confirm;
            });
            try (var wire = new SyntheticCodexPipe(); var rpc = rpc(wire)) {
                wire.send(EMPTY + START + DONE + READ);
                assertThrows(IOException.class, () -> login.login(rpc, approved::get));
                assertFalse(rpc.connected());
            }
        }
    }
}
