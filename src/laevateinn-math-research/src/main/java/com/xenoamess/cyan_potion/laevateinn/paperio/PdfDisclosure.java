package com.xenoamess.cyan_potion.laevateinn.paperio;

import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSObject;
import org.apache.pdfbox.cos.COSStream;
import org.apache.pdfbox.cos.COSString;
import org.apache.pdfbox.io.RandomAccessReadBuffer;
import org.apache.pdfbox.pdfparser.PDFParser;
import org.apache.pdfbox.pdmodel.PDDocument;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.EnumSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/** Structural privacy review of an exact PDF snapshot. Visible page content still needs human review. */
public final class PdfDisclosure {
    /** Fixed categories only. No document text, author, annotation, file name or URL is returned. */
    public enum Risk {
        AUTHOR("未确认作者"), PROPERTIES("文档属性"), XMP("XMP 元数据"), ANNOTATION("批注"),
        ATTACHMENT("附件"), ACTION("外部动作或脚本"), FORM("表单或签名"), HISTORY("历史版本");

        private final String label;

        Risk(String label) {
            this.label = label;
        }

        @Override public String toString() {
            return label;
        }
    }

    private static final COSName TEX_FILE = COSName.getPDFName("PTEX.FileName");
    private static final Set<String> ACTIONS = Set.of("JavaScript", "Launch", "URI", "GoToR", "GoToE",
            "SubmitForm", "ImportData", "Rendition", "RichMediaExecute", "Sound", "Movie");

    private PdfDisclosure() { }

    /**
     * Inspects PDF dictionaries without executing actions, expanding attachments or interpreting XML.
     * Only exact public bylines are accepted. The single-file release has no approved sidecar data.
     *
     * @param pdf original bytes from {@link PaperPdf#readValidated}
     * @param authors approved public author names in order
     * @param title approved manuscript title
     * @param summary approved abstract
     * @param keywords approved public keywords
     * @return immutable categories requiring cleanup before publication
     * @throws IOException if the review cannot be completed
     */
    public static Set<Risk> inspect(byte[] pdf, List<String> authors, String title, String summary,
                                    List<String> keywords) throws IOException {
        return inspect(pdf, authors, title, summary, keywords, ignored -> true);
    }

    /** Check each bookmark and accessibility string independently. Non-text fields pass null. */
    public static Set<Risk> inspect(byte[] pdf, List<String> authors, String title, String summary,
                                    List<String> keywords, Predicate<String> approvedText) throws IOException {
        var risks = EnumSet.noneOf(Risk.class);
        try (var source = new RandomAccessReadBuffer(pdf);
             PDDocument document = new PDFParser(source).parse(false)) {
            if (document.isEncrypted()) throw new IOException();
            var objects = document.getDocument();
            var trailer = objects.getTrailer();
            if (trailer.containsKey(COSName.PREV)) risks.add(Risk.HISTORY);
            var info = trailer.getCOSDictionary(COSName.INFO);
            if (info != null) {
                checkProperties(info, title, summary, keywords, risks);
            } else if (trailer.containsKey(COSName.INFO)) {
                risks.add(Risk.PROPERTIES);
            }

            // The xref can also contain unlinked objects. Walk direct children iteratively, including
            // page resources, name trees and chained actions. Never read an embedded file's payload.
            var pending = new ArrayDeque<COSBase>();
            var seen = Collections.newSetFromMap(new IdentityHashMap<COSBase, Boolean>());
            pending.add(trailer);
            for (var key : List.copyOf(objects.getXrefTable().keySet())) {
                if (key.getNumber() > 0) pending.add(objects.getObjectFromPool(key));
            }
            while (!pending.isEmpty()) {
                COSBase value = pending.removeLast();
                if (value instanceof COSObject reference) {
                    value = reference.getObject();
                    if (value == null) throw new IOException();
                }
                if (value instanceof COSDictionary dict && seen.add(dict)) {
                    checkDictionary(dict, authors, risks);
                    if (!approvedProperties(dict, approvedText)) risks.add(Risk.PROPERTIES);
                    dict.getValues().forEach(pending::addLast);
                } else if (value instanceof COSArray array && seen.add(array)) {
                    array.forEach(pending::addLast);
                }
            }
            return Collections.unmodifiableSet(risks);
        } catch (IOException | RuntimeException invalid) {
            // Parser errors may include object contents or private identifiers.
            throw new IOException("无法完成 PDF 隐私检查，请核对文件。");
        }
    }

    // Outline and accessibility text can be absent from both Info and the extracted page text.
    // T and E have unrelated meanings elsewhere. A structure element may omit its Type.
    private static boolean approvedProperties(COSDictionary dict, Predicate<String> approvedText) {
        boolean element = COSName.STRUCT_ELEM.equals(dict.getCOSName(COSName.TYPE))
                || dict.containsKey(COSName.P) && dict.getCOSName(COSName.S) != null;
        return (!dict.containsKey(COSName.PARENT) || approvedField(dict, COSName.TITLE, approvedText))
                && approvedField(dict, COSName.ALT, approvedText)
                && approvedField(dict, COSName.ACTUAL_TEXT, approvedText)
                && (!element || approvedField(dict, COSName.T, approvedText)
                        && approvedField(dict, COSName.E, approvedText));
    }

    private static boolean approvedField(COSDictionary dict, COSName key, Predicate<String> approvedText) {
        return !dict.containsKey(key) || approvedText.test(dict.getString(key));
    }

    private static void checkProperties(COSDictionary info, String title, String summary, List<String> keywords,
                                        Set<Risk> risks) {
        for (var key : info.keySet()) {
            if (COSName.AUTHOR.equals(key)) continue;
            var field = info.getDictionaryObject(key);
            if (field instanceof COSString string) {
                String value = string.getString();
                if (value.isBlank() && Set.of(COSName.CREATOR, COSName.PRODUCER, COSName.SUBJECT,
                        COSName.TITLE, COSName.KEYWORDS).contains(key)) continue;
                boolean approved = switch (key.getName()) {
                    case "Title" -> value.equals(title);
                    case "Subject" -> value.equals(summary) || value.equals("Research notes (plain-text draft)");
                    case "Keywords" -> value.equals(String.join(", ", keywords));
                    case "CreationDate", "ModDate" -> value.matches("D:[0-9]{4,14}(?:Z|[+-][0-9]{2}'[0-9]{2}')?");
                    default -> false;
                };
                if (approved) continue;
            }
            risks.add(Risk.PROPERTIES);
        }
    }

    private static void checkDictionary(COSDictionary dict, List<String> authors, Set<Risk> risks) {
        COSName type = dict.getCOSName(COSName.TYPE);
        if (dict.containsKey(COSName.AUTHOR)) {
            String name = dict.getString(COSName.AUTHOR);
            if (name == null || (!name.isBlank() && !authors.contains(name)
                    && !name.equals(String.join("; ", authors)))) {
                risks.add(Risk.AUTHOR);
            }
        }
        if (dict.containsKey(COSName.METADATA) || COSName.METADATA.equals(type)) risks.add(Risk.XMP);
        if (dict.containsKey(COSName.PIECE_INFO)) risks.add(Risk.PROPERTIES);
        // An included diagram can retain a local source path outside the document Info dictionary.
        // Treat this only as metadata. Never resolve or display the path.
        if (dict.containsKey(TEX_FILE)) {
            String file = dict.getString(TEX_FILE);
            if (file == null || file.startsWith("/") || file.startsWith("\\") || file.startsWith("~")
                    || file.contains("../") || file.contains("..\\") || file.contains(":") || file.contains("@")) {
                risks.add(Risk.PROPERTIES);
            }
        }
        if (dict.containsKey(COSName.AF) || dict.containsKey(COSName.EF) || dict.containsKey(COSName.EMBEDDED_FILES)
                || COSName.EMBEDDED_FILE.equals(type) || COSName.FILESPEC.equals(type)
                || "FileAttachment".equals(dict.getNameAsString(COSName.SUBTYPE))) {
            risks.add(Risk.ATTACHMENT);
        }
        var annotations = dict.getDictionaryObject(COSName.ANNOTS);
        // Type is optional. A removed comment can still be referenced by the structure tree.
        boolean untypedAnnotation = type == null && dict.getCOSArray(COSName.RECT) != null
                && dict.getCOSName(COSName.SUBTYPE) != null;
        if (COSName.ANNOT.equals(type) || untypedAnnotation || annotations != null
                && (!(annotations instanceof COSArray items) || items.size() > 0)) {
            risks.add(Risk.ANNOTATION);
        }
        if (dict.containsKey(COSName.ACRO_FORM) || dict.containsKey(COSName.XFA)
                || COSName.SIG.equals(type) || COSName.SIG.equals(dict.getCOSName(COSName.FT))) {
            risks.add(Risk.FORM);
        }
        if (dict.containsKey(COSName.JS) || dict.containsKey(COSName.JAVA_SCRIPT) || dict.containsKey(COSName.URI)
                || dict.containsKey(COSName.AA) || dict instanceof COSStream && dict.containsKey(COSName.F)
                || ACTIONS.contains(dict.getNameAsString(COSName.S, ""))) {
            risks.add(Risk.ACTION);
        }
    }
}
