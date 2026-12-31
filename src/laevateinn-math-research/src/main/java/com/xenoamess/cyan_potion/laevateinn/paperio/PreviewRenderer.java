package com.xenoamess.cyan_potion.laevateinn.paperio;

import org.apache.pdfbox.contentstream.operator.Operator;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.filter.MissingImageReaderException;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.graphics.image.PDImage;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.rendering.PageDrawer;
import org.apache.pdfbox.rendering.PageDrawerParameters;

import java.awt.geom.AffineTransform;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.List;

/** PDFBox normally logs a failed image and continues. The image can be the entire scanned page. */
final class PreviewRenderer extends PDFRenderer {
    private final int pageIndex;

    PreviewRenderer(PDDocument document, int pageIndex) {
        super(document);
        this.pageIndex = pageIndex;
        setSubsamplingAllowed(true);
    }

    // PDFBox estimates the source area with int arithmetic. Stencils can bypass
    // subsampling entirely, so reject those if a full decode would exceed the budget.
    private int minimumSample(PDImage image) throws PaperPdf.ImageUnavailable {
        int w = image.getWidth(), h = image.getHeight();
        long area = (long) w * h;
        if (w <= 0 || h <= 0 || area > Integer.MAX_VALUE) throw new PaperPdf.ImageUnavailable(pageIndex);
        if (area <= PaperPdf.MAX_PREVIEW_PIXELS) return 1;
        if (image.isStencil()) throw new PaperPdf.ImageUnavailable(pageIndex);
        int sample = (int) Math.ceil(Math.sqrt((double) area / PaperPdf.MAX_PREVIEW_PIXELS));
        while ((long) Math.ceilDiv(w, sample) * Math.ceilDiv(h, sample) > PaperPdf.MAX_PREVIEW_PIXELS) {
            sample++;
        }
        if (sample > Math.min(w, h)) throw new PaperPdf.ImageUnavailable(pageIndex);
        return sample;
    }

    @Override protected PageDrawer createPageDrawer(PageDrawerParameters parameters) throws IOException {
        var drawer = new PageDrawer(parameters) {
            private int sample;

            @Override protected int getSubsampling(PDImage image, AffineTransform transform) {
                return Math.max(sample, super.getSubsampling(image, transform));
            }

            @Override public void drawImage(PDImage image) throws IOException {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                sample = minimumSample(image);
                try {
                    super.drawImage(image);
                } catch (InterruptedIOException stopped) {
                    throw stopped;
                } catch (IOException unreadable) {
                    throw new PaperPdf.ImageUnavailable(pageIndex);
                }
            }

            @Override protected void operatorException(Operator operator, List<COSBase> operands, IOException error)
                    throws IOException {
                // An outer form's Do operator must also propagate a failed nested image.
                if (error instanceof PaperPdf.ImageUnavailable || error instanceof InterruptedIOException) throw error;
                if (error instanceof MissingImageReaderException) throw new PaperPdf.ImageUnavailable(pageIndex);
                super.operatorException(operator, operands, error);
            }
        };
        drawer.setAnnotationFilter(annotation -> false);
        return drawer;
    }
}
