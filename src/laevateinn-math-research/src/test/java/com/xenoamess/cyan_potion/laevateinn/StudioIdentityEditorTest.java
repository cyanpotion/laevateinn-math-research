package com.xenoamess.cyan_potion.laevateinn;

import com.xenoamess.cyan_potion.laevateinn.identity.IdentityBook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.Color;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.datatransfer.Clipboard;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_A;
import static org.lwjgl.glfw.GLFW.GLFW_MOD_CONTROL;

/** Render the private editor without opening a native picker or using the desktop clipboard. */
final class StudioIdentityEditorTest {
    private static final Rectangle PREVIEW = new Rectangle(832, 222, 520, 325);
    private record Export(BufferedImage image, Consumer<String> reply) {}

    @TempDir Path profile;
    private final Clipboard clipboard = new Clipboard("identity-editor");
    private final StudioForm form = new StudioForm(clipboard);
    private final List<Export> exports = new ArrayList<>();
    private StudioCanvas canvas;
    private IdentityBook book;

    @BeforeEach void setup() throws IOException {
        canvas = new StudioCanvas();
        book = new IdentityBook(profile);
        book.save("""
                别名=仅本机甲
                原文姓名=林晴
                英文署名=Qing Lin
                机构=星屿大学
                邮箱=first@example.invalid
                ORCID=0000-0000-0000-001X
                地址=Private Street
                博士专用称呼=林博士
                昵称=本地昵称
                """);
        open();
    }

    private void open() throws IOException {
        form.identity(new StudioIdentityFields(new IdentityBook(profile)), () -> {},
                (image, result) -> exports.add(new Export(image, result)));
        assertTrue(form.showing());
        paint();
    }

    private void paint() {
        canvas.g = canvas.frame.createGraphics();
        try {
            canvas.g.setColor(Color.WHITE);
            canvas.g.fillRect(0, 0, canvas.frame.getWidth(), canvas.frame.getHeight());
            canvas.area("underlying_window", 0, 0, 10, 10, false);
            form.paint(canvas);
        } finally {
            canvas.g.dispose();
        }
        var ids = new HashSet<String>();
        var screen = new Rectangle(canvas.frame.getWidth(), canvas.frame.getHeight());
        assertFalse(canvas.controls.isEmpty());
        for (int i = 0; i < canvas.controls.size(); i++) {
            var c = canvas.controls.get(i);
            assertTrue(c.nativeOnly() && c.id().matches("form_[a-z0-9_]+"), c.id());
            assertTrue(ids.add(c.id()), c.id());
            var bounds = new Rectangle(c.x(), c.y(), c.w(), c.h());
            assertTrue(screen.contains(bounds), c.id());
            assertEquals(c.id(), canvas.hit(c.x() + c.w() / 2, c.y() + c.h() / 2));
            for (int j = 0; j < i; j++) {
                var other = canvas.controls.get(j);
                assertFalse(bounds.intersects(other.x(), other.y(), other.w(), other.h()),
                        c.id() + " intersects " + other.id());
            }
        }
    }

    private StudioCanvas.Control click(String id) {
        var c = canvas.find(id);
        assertNotNull(c, id);
        form.click(id, c.x() + c.w() / 2, c.y() + c.h() / 2);
        if (form.showing()) paint();
        return c;
    }

    private void replace(String id, String text) {
        click(id);
        form.key(GLFW_KEY_A, GLFW_MOD_CONTROL);
        form.type(text);
        paint();
    }

    private static int[] pixels(BufferedImage image) {
        return image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth());
    }

    private int[] preview() {
        return canvas.frame.getRGB(PREVIEW.x, PREVIEW.y, PREVIEW.width, PREVIEW.height, null, 0, PREVIEW.width);
    }

    private static void assertPreview(int[] visible, BufferedImage card) {
        var scaled = new BufferedImage(PREVIEW.width, PREVIEW.height, BufferedImage.TYPE_INT_ARGB);
        var g = scaled.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.drawImage(card, 0, 0, PREVIEW.width, PREVIEW.height, null);
        } finally {
            g.dispose();
        }
        assertEquals(-1, Arrays.mismatch(visible, pixels(scaled)), "First mismatching preview pixel");
    }

    private void assertExport(BufferedImage expected) throws IOException {
        int[] visible = preview();
        int before = exports.size();
        click("form_export");
        assertEquals(before + 1, exports.size());
        var saved = exports.getLast();
        assertEquals(expected.getWidth(), saved.image().getWidth());
        assertEquals(expected.getHeight(), saved.image().getHeight());
        var bytes = new ByteArrayOutputStream();
        try (var output = new MemoryCacheImageOutputStream(bytes)) {
            assertTrue(ImageIO.write(saved.image(), "png", output));
        }
        // ImageIO.read closes the supplied image stream after decoding.
        var png = ImageIO.read(new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes.toByteArray())));
        assertNotNull(png);
        assertEquals(-1, Arrays.mismatch(pixels(expected), pixels(png)), "First mismatching PNG pixel");
        assertPreview(visible, png);
        saved.reply().accept("身份卡已保存至 合成测试.png");
        paint();
        assertNotNull(canvas.find("form_export"));
    }

    @Test void independentModeRemovesAllSixTargetsAndNeitherTypingNorTabCanEditThem() throws IOException {
        var ids = List.of("institution", "department", "lab", "position", "other", "office");
        click("form_tab_1");
        replace("form_position", "助教");
        var previous = preview();
        int oldScope = form.scope();
        click("form_independent_1");
        assertNotEquals(oldScope, form.scope());
        for (String id : ids) {
            assertNull(canvas.find("form_" + id));
            form.click("form_" + id, 92, 261);
            form.type("误入");
        }
        form.key(GLFW_KEY_A, GLFW_MOD_CONTROL);
        clipboard.setContents(new java.awt.datatransfer.StringSelection("不得粘贴"), null);
        form.key(org.lwjgl.glfw.GLFW.GLFW_KEY_V, GLFW_MOD_CONTROL);
        form.scroll(1);
        click("form_independent_0");
        assertArrayEquals(previous, preview());
        for (String id : ids) assertNotNull(canvas.find("form_" + id));
        click("form_independent_1");
        click("form_corresponding_1");
        click("form_tab_1");
        form.key(org.lwjgl.glfw.GLFW.GLFW_KEY_TAB, 0);
        paint();
        assertNotNull(canvas.find("form_email"));
        form.key(org.lwjgl.glfw.GLFW.GLFW_KEY_TAB, org.lwjgl.glfw.GLFW.GLFW_MOD_SHIFT);
        paint();
        assertNotNull(canvas.find("form_orcid"));
        var expected = new LinkedHashMap<>(new StudioIdentityFields(book).preview());
        expected.put("独立研究者", "是");
        expected.put("通信作者", "是");
        expected.put("机构", "");
        assertExport(StudioIdentityCard.render(expected, false, true));
        click("form_confirm");
        assertFalse(form.showing());
        open();
        click("form_tab_1");
        for (String id : ids) assertNull(canvas.find("form_" + id));
        click("form_independent_2");
        for (String id : ids) assertNotNull(canvas.find("form_" + id));
        var saved = new StudioIdentityFields(book);
        assertEquals("是", saved.get("通信作者"));
        assertFalse(book.template().contains("星屿大学"));
        assertFalse(book.template().contains("助教"));
    }

    @Test void preferenceFitsTheLabelAndSavesTheEnteredTextVerbatim() throws IOException {
        click("form_tab_3");
        var field = canvas.find("form_private_name");
        assertNotNull(field);
        assertTrue(field.nativeOnly());
        canvas.g = canvas.frame.createGraphics();
        try {
            assertTrue(canvas.width("莱雯婷专用称呼", 20) + canvas.width("4096 / 4096", 16) < field.w());
        } finally {
            canvas.g.dispose();
        }
        assertEquals("林博士", new StudioIdentityFields(book).get("莱雯婷专用称呼"));
        replace("form_private_name", "周博士");
        click("form_confirm");
        assertTrue(new IdentityBook(profile).template().contains("\n莱雯婷专用称呼=周博士\n"));
    }

    @Test void qrCarriesTheWholeDraftIndependentlyOfThePrintedEmail() throws IOException {
        String original = book.template();
        var draft = new LinkedHashMap<>(new StudioIdentityFields(book).preview());
        assertPreview(preview(), StudioIdentityCard.render(draft, false, true));
        replace("form_name", "林星");
        draft.put("原文姓名", "林星");
        click("form_tab_2");
        var beforeMailEdit = preview();
        replace("form_email", "draft@example.invalid");
        draft.put("邮箱", "draft@example.invalid");
        assertFalse(Arrays.equals(beforeMailEdit, preview()), "The default QR includes the unprinted mailbox");
        assertExport(StudioIdentityCard.render(draft, false, true));
        click("form_include_email");
        assertExport(StudioIdentityCard.render(draft, true, true));
        click("form_include_qr");
        assertExport(StudioIdentityCard.render(draft, true, false));
        click("form_include_email");
        var publicFields = Map.of("原文姓名", "林星", "英文署名", "Qing Lin", "机构", "星屿大学",
                "ORCID", "0000-0000-0000-001X");
        assertExport(StudioIdentityCard.render(publicFields, false, false));
        assertEquals(original, book.template());
        assertNull(clipboard.getContents(null));
    }

    @Test void anotherBylineUnderANewAliasNeverInheritsTheDisplayedAuthorsContact() throws IOException {
        String original = book.template();
        click("form_include_email");
        replace("form_alias", "仅本机乙");
        replace("form_byline", "New Author");
        var expected = new LinkedHashMap<>(new StudioIdentityFields(book).values());
        expected.replaceAll((key, value) -> "");
        expected.put("别名", "仅本机乙");
        expected.put("英文署名", "New Author");
        assertExport(StudioIdentityCard.render(expected, true, true));
        assertEquals(original, book.template());
    }

    @Test void switchingAndCreatingCardsResetBothExportOptions() throws IOException {
        var first = new StudioIdentityFields(book).preview();
        form.clear();
        book.save("别名=仅本机乙\n英文署名=Second Author\n邮箱=second@example.invalid");
        open();
        click("form_include_email");
        click("form_include_qr");
        click("form_switch");
        click("form_pick_0");
        assertPreview(preview(), StudioIdentityCard.render(first, false, true));
        click("form_include_email");
        click("form_include_qr");
        click("form_new");
        replace("form_alias", "新身份");
        click("form_tab_2");
        replace("form_email", "new@example.invalid");
        var draft = new LinkedHashMap<>(first);
        draft.replaceAll((key, value) -> "");
        draft.put("别名", "新身份");
        draft.put("邮箱", "new@example.invalid");
        assertExport(StudioIdentityCard.render(draft, false, true));
    }

    @Test void repeatedExportAndLateResultCannotAffectTheReopenedEditor() throws IOException {
        var defaultCard = preview();
        click("form_include_email");
        assertFalse(Arrays.equals(defaultCard, preview()));
        click("form_include_qr");
        var button = click("form_export");
        assertNull(canvas.find("form_export"));
        // Even a click already queued with the previous control id cannot open a second picker.
        form.click(button.id(), button.x() + button.w() / 2, button.y() + button.h() / 2);
        assertEquals(1, exports.size());
        click("form_cancel");
        assertFalse(form.showing());
        open();
        assertArrayEquals(defaultCard, preview());
        replace("form_name", "新草稿");
        click("form_export");
        assertEquals(2, exports.size());
        int scope = form.scope();
        var waiting = pixels(canvas.frame);
        exports.getFirst().reply().accept("身份卡已保存至 仅旧窗口可见.png");
        paint();
        assertEquals(scope, form.scope());
        assertNull(canvas.find("form_export"));
        assertEquals(-1, Arrays.mismatch(waiting, pixels(canvas.frame)), "A late callback changed the new form");
        exports.getLast().reply().accept("已取消保存身份卡。");
        paint();
        assertNotNull(canvas.find("form_export"));
        assertTrue(form.showing());
    }

    @Test void tabsAndManagementPromptsExposeOnlyDistinctLocalControls() throws IOException {
        for (int i = 0; i < 4; i++) {
            click("form_tab_" + i);
            assertNotNull(canvas.find("form_export"));
            assertNotNull(canvas.find("form_include_email"));
            assertNotNull(canvas.find("form_include_qr"));
            for (var c : canvas.controls)
                assertFalse(PREVIEW.intersects(c.x(), c.y(), c.w(), c.h()), c.id());
        }
        click("form_delete");
        assertNotNull(canvas.find("form_proceed"));
        form.clear();
        book.save("别名=仅本机乙\n英文署名=Second Author");
        open();
        click("form_switch");
        assertNotNull(canvas.find("form_pick_0"));
        form.clear();
        open();
        click("form_new");
        replace("form_alias", "新草稿");
        click("form_cancel");
        assertNotNull(canvas.find("form_discard"));
        assertTrue(exports.isEmpty());
    }
}
