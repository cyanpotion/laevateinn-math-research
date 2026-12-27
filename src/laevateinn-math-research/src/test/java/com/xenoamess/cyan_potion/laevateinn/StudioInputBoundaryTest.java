package com.xenoamess.cyan_potion.laevateinn;

import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.MemberReferenceTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreeScanner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.lang.model.element.Name;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

final class StudioInputBoundaryTest {
    // ExitWarning and TrayPopup can still use buttons and dialogs. Neither gets a file-wide exemption.
    private static final Set<String> EXTERNAL_INPUT = Set.of(
            "JTextField", "JFormattedTextField", "JPasswordField", "JTextArea", "JEditorPane", "JTextPane",
            "JTextComponent", "TextArea", "TextField", "TextComponent",
            "showInputDialog", "showInternalInputDialog", "setWantsInput", "setSelectionValues", "getInputValue");

    @Test void allPlayerTextAndSecretsStayInTheGameWindow() throws IOException {
        Path sources = Path.of("src/main/java");
        Path entry = Path.of("com/xenoamess/cyan_potion/laevateinn/window/ResearchScene.java");
        if (!Files.isRegularFile(sources.resolve(entry))) sources = Path.of("src/laevateinn-math-research").resolve(sources);
        assertTrue(Files.isRegularFile(sources.resolve(entry)), "Missing game sources");
        try (var files = Files.walk(sources)) {
            var java = files.filter(path -> path.toString().endsWith(".java") && Files.isRegularFile(path)).toList();
            assertEquals(Map.of(), externalInputs(java), "Use the in-game editor for player input");
        }
    }

    @Test void catchesQualifiedTypesStaticCallsAndReferencesButIgnoresProseAndButtons(@TempDir Path temp)
            throws IOException {
        Path source = Files.writeString(temp.resolve("Sample.java"), """
                import javax.swing.*;
                import static javax.swing.JOptionPane.*;
                class Sample {
                    // JButton and JDialog are fine. Do not introduce a JEditorPane.
                    JButton exit = new JButton("JTextPane");
                    JDialog warning = new JOptionPane("Exit?", WARNING_MESSAGE).createDialog("Exit");
                    void edit() {
                        new JTextArea();
                        new java.awt.TextField();
                        new javax.swing.JPasswordField();
                        showInputDialog("Title");
                        new JOptionPane().setWantsInput(true);
                        java.util.function.BiFunction<java.awt.Component, Object, String> ask =
                                JOptionPane::showInternalInputDialog;
                    }
                }
                """);
        assertEquals(Map.of(source.toAbsolutePath(), Set.of("JTextArea", "TextField", "JPasswordField",
                "showInputDialog", "setWantsInput", "showInternalInputDialog")), externalInputs(List.of(source)));
    }

    // Parse only. No production classes are loaded, compiled, or run by this check.
    private static Map<Path, Set<String>> externalInputs(List<Path> sources) throws IOException {
        var compiler = ToolProvider.getSystemJavaCompiler();
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        var found = new TreeMap<Path, Set<String>>();
        try (var files = compiler.getStandardFileManager(diagnostics, null, UTF_8)) {
            var task = (JavacTask) compiler.getTask(null, files, diagnostics, List.of("-proc:none"), null,
                    files.getJavaFileObjectsFromPaths(sources));
            for (var unit : task.parse()) {
                new TreeScanner<Void, Void>() {
                    private void check(Name name) {
                        String token = name.toString();
                        if (EXTERNAL_INPUT.contains(token)) {
                            Path path = Path.of(unit.getSourceFile().toUri());
                            found.computeIfAbsent(path, ignored -> new TreeSet<>()).add(token);
                        }
                    }

                    @Override public Void visitIdentifier(IdentifierTree tree, Void unused) {
                        check(tree.getName());
                        return null;
                    }

                    @Override public Void visitMemberSelect(MemberSelectTree tree, Void unused) {
                        check(tree.getIdentifier());
                        return super.visitMemberSelect(tree, unused);
                    }

                    @Override public Void visitMemberReference(MemberReferenceTree tree, Void unused) {
                        check(tree.getName());
                        return super.visitMemberReference(tree, unused);
                    }
                }.scan(unit, null);
            }
        }
        assertTrue(diagnostics.getDiagnostics().stream().noneMatch(d -> d.getKind() == Diagnostic.Kind.ERROR),
                () -> diagnostics.getDiagnostics().toString());
        return found;
    }
}
