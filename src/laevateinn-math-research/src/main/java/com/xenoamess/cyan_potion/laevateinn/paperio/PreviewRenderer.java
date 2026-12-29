package com.xenoamess.cyan_potion.laevateinn.paperio;

import org.apache.pdfbox.contentstream.operator.Operator;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.filter.MissingImageReaderException;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.graphics.image.PDImage;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.rendering.PageDrawer;
import org.apache.pdfbox.rendering.PageDrawerParameters;

import java.io.IOException;
import java.util.List;

/** PDFBox normally logs a failed image and continues. The image can be the entire scanned page. */
final class PreviewRenderer extends PDFRenderer {
    PreviewRenderer(PDDocument document) {
        super(document);
        setSubsamplingAllowed(true);
    }

    @Override protected PageDrawer createPageDrawer(PageDrawerParameters parameters) throws IOException {
        var drawer = new PageDrawer(parameters) {
            @Override public void drawImage(PDImage image) throws IOException {
                try {
                    super.drawImage(image);
                } catch (IOException unreadable) {
                    throw new PaperPdf.ImageUnavailable();
                }
            }

            @Override protected void operatorException(Operator operator, List<COSBase> operands, IOException error)
                    throws IOException {
                // An outer form's Do operator must also propagate a failed nested image.
                if (error instanceof PaperPdf.ImageUnavailable) throw error;
                if (error instanceof MissingImageReaderException) throw new PaperPdf.ImageUnavailable();
                super.operatorException(operator, operands, error);
            }
        };
        drawer.setAnnotationFilter(annotation -> false);
        return drawer;
    }
}
