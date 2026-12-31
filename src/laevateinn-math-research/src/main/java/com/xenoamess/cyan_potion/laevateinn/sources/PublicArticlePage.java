package com.xenoamess.cyan_potion.laevateinn.sources;

import javax.swing.text.MutableAttributeSet;
import javax.swing.text.html.HTML;
import javax.swing.text.html.HTMLEditorKit;
import javax.swing.text.html.parser.ParserDelegator;
import java.io.IOException;
import java.io.StringReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** Parse one landing page without running scripts, submitting forms or fetching embedded resources. */
final class PublicArticlePage extends HTMLEditorKit.ParserCallback {
    private String base, link;
    private int priority;
    private boolean conflict, restricted;

    static URI download(URI page, byte[] content) throws IOException {
        var parser = new PublicArticlePage();
        try {
            new ParserDelegator().parse(new StringReader(new String(content, StandardCharsets.UTF_8)), parser, true);
        } catch (RuntimeException | StackOverflowError invalid) {
            throw new IOException();
        }
        if (parser.restricted || parser.conflict || parser.link == null) throw new IOException();
        var base = parser.base == null ? page : PublicAddress.resolve(page, parser.base);
        return PublicAddress.resolve(base, parser.link);
    }

    @Override public void handleSimpleTag(HTML.Tag tag, MutableAttributeSet attrs, int position) {
        if (tag == HTML.Tag.BASE) {
            if (base != null) restricted = true;
            base = (String) attrs.getAttribute(HTML.Attribute.HREF);
        }
        if (tag == HTML.Tag.INPUT && "password".equalsIgnoreCase((String) attrs.getAttribute(HTML.Attribute.TYPE)))
            restricted = true;
        if (tag == HTML.Tag.META) {
            String name = (String) attrs.getAttribute(HTML.Attribute.NAME);
            String content = (String) attrs.getAttribute(HTML.Attribute.CONTENT);
            if ("citation_pdf_url".equalsIgnoreCase(name)) choose(content, 3);
            if ("citation_access".equalsIgnoreCase(name) && !"open".equalsIgnoreCase(content)) restricted = true;
        }
        if (tag == HTML.Tag.LINK && "application/pdf".equalsIgnoreCase((String) attrs.getAttribute(HTML.Attribute.TYPE)))
            choose((String) attrs.getAttribute(HTML.Attribute.HREF), 2);
    }

    @Override public void handleStartTag(HTML.Tag tag, MutableAttributeSet attrs, int position) {
        if (tag != HTML.Tag.A) return;
        String href = (String) attrs.getAttribute(HTML.Attribute.HREF);
        if (href != null && (href.toLowerCase(Locale.ROOT).endsWith(".pdf")
                || "application/pdf".equalsIgnoreCase((String) attrs.getAttribute(HTML.Attribute.TYPE)))) choose(href, 1);
    }

    private void choose(String href, int rank) {
        if (rank < priority || href == null || href.isBlank()) return;
        if (rank == priority) conflict |= !link.equals(href);
        else {
            priority = rank;
            link = href;
            conflict = false;
        }
    }
}
