package home.gallery;

import android.content.ContentResolver;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.ImageDecoder;
import android.graphics.PointF;
import android.graphics.RectF;
import android.net.Uri;

import com.tom_roush.pdfbox.android.PDFBoxResourceLoader;
import com.tom_roush.pdfbox.pdmodel.PDDocument;
import com.tom_roush.pdfbox.pdmodel.PDPage;
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream;
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle;
import com.tom_roush.pdfbox.pdmodel.font.PDFont;
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font;
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory;
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject;
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState;
import com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode;
import com.tom_roush.pdfbox.text.PDFTextStripper;
import com.tom_roush.pdfbox.text.TextPosition;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * PDF changes via PdfBox. Every operation rewrites the working file, so the viewer can simply
 * re-render it and undo is "go back to the previous file".
 * Coordinates in this class are PDF points with the origin at the TOP-left of the crop box.
 */
final class PdfDoc {
    /** One line of existing text on a page. */
    static final class Line {
        final RectF box;
        final float baseline, size;
        final String text;
        final boolean bold, serif;

        Line(RectF box, float baseline, float size, String text, boolean bold, boolean serif) {
            this.box = box;
            this.baseline = baseline;
            this.size = size;
            this.text = text;
            this.bold = bold;
            this.serif = serif;
        }
    }

    /** A freehand stroke or highlighter drag. */
    static final class Stroke {
        final List<PointF> points = new ArrayList<>();
        final int color;
        final float width;
        final boolean highlight;

        Stroke(int color, float width, boolean highlight) {
            this.color = color;
            this.width = width;
            this.highlight = highlight;
        }
    }

    private static final String[] SANS = {"/system/fonts/RobotoStatic-Regular.ttf", "/system/fonts/Roboto-Regular.ttf", "/system/fonts/DroidSans.ttf"};
    private static final String[] SERIF = {"/system/fonts/NotoSerif-Regular.ttf"};
    private static final String[] SERIF_BOLD = {"/system/fonts/NotoSerif-Bold.ttf"};

    private static boolean initialized;

    private PdfDoc() {
    }

    static synchronized void init(Context c) {
        if (!initialized) {
            PDFBoxResourceLoader.init(c.getApplicationContext());
            initialized = true;
        }
    }

    static void copy(ContentResolver cr, Uri from, File to) throws IOException {
        try (InputStream in = cr.openInputStream(from); OutputStream out = new FileOutputStream(to)) {
            if (in == null) throw new IOException("cannot open " + from);
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }

    // --- reading ---

    static List<Line> lines(File file, int pageIndex) throws IOException {
        try (PDDocument doc = PDDocument.load(file)) {
            PDPage page = doc.getPage(pageIndex);
            PDRectangle crop = page.getCropBox();
            List<Line> out = new ArrayList<>();
            PDFTextStripper stripper = new PDFTextStripper() {
                @Override
                protected void writeString(String text, List<TextPosition> positions) {
                    if (positions.isEmpty() || text.trim().isEmpty()) return;
                    TextPosition first = positions.get(0), last = positions.get(positions.size() - 1);
                    float size = 0;
                    for (TextPosition p : positions) size = Math.max(size, p.getFontSizeInPt());
                    if (size <= 0) size = first.getHeightDir() * 1.4f;
                    float left = first.getXDirAdj();
                    float right = last.getXDirAdj() + last.getWidthDirAdj();
                    float baseline = first.getYDirAdj();
                    RectF box = new RectF(left - 0.5f, baseline - size * 0.92f, right + 0.5f, baseline + size * 0.28f);
                    String font = first.getFont() != null && first.getFont().getName() != null
                            ? first.getFont().getName().toLowerCase(Locale.ROOT) : "";
                    boolean bold = font.contains("bold") || font.contains("black") || font.contains("heavy");
                    boolean serif = font.contains("times") || font.contains("serif") && !font.contains("sans")
                            || font.contains("georgia") || font.contains("garamond") || font.contains("cambria");
                    out.add(new Line(box, baseline, size, text, bold, serif));
                }
            };
            stripper.setSortByPosition(true);
            stripper.setStartPage(pageIndex + 1);
            stripper.setEndPage(pageIndex + 1);
            stripper.getText(doc);
            // TextPosition coordinates are relative to the media box; the renderer shows the crop box.
            PDRectangle media = page.getMediaBox();
            float dx = crop.getLowerLeftX() - media.getLowerLeftX();
            float dy = media.getUpperRightY() - crop.getUpperRightY();
            if (dx != 0 || dy != 0) {
                List<Line> shifted = new ArrayList<>();
                for (Line l : out) {
                    RectF b = new RectF(l.box);
                    b.offset(-dx, -dy);
                    shifted.add(new Line(b, l.baseline - dy, l.size, l.text, l.bold, l.serif));
                }
                return shifted;
            }
            return out;
        }
    }

    // --- editing ---

    /**
     * Replaces a line: paints over the old glyphs with the background colour and writes the new
     * text at the same baseline, in a matching size and a similar typeface.
     */
    static void replaceText(File in, File out, int pageIndex, Line line, String text, int color) throws IOException {
        try (PDDocument doc = PDDocument.load(in)) {
            PDPage page = doc.getPage(pageIndex);
            PDRectangle crop = page.getCropBox();
            // Really delete the old glyphs, so the old text can't be found or copied any more.
            int removed = TextRemover.remove(doc, page, line.box);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true)) {
                if (removed == 0) {
                    // Text sits somewhere we can't edit (e.g. inside a form XObject): cover it instead.
                    cs.setNonStrokingColor(1f, 1f, 1f);
                    RectF b = line.box;
                    cs.addRect(crop.getLowerLeftX() + b.left, crop.getUpperRightY() - b.bottom, b.width(), b.height());
                    cs.fill();
                }
                if (!text.isEmpty()) drawText(doc, cs, crop, line.box.left + 0.5f, line.baseline, line.size, text, color, line.bold, line.serif);
            }
            doc.save(out);
        }
    }

    static void addText(File in, File out, int pageIndex, float x, float baseline, float size, String text, int color) throws IOException {
        try (PDDocument doc = PDDocument.load(in)) {
            PDPage page = doc.getPage(pageIndex);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true)) {
                drawText(doc, cs, page.getCropBox(), x, baseline, size, text, color, false, false);
            }
            doc.save(out);
        }
    }

    private static void drawText(PDDocument doc, PDPageContentStream cs, PDRectangle crop, float x, float baseline,
                                 float size, String text, int color, boolean bold, boolean serif) throws IOException {
        PDFont font = font(doc, serif ? (bold ? SERIF_BOLD : SERIF) : SANS);
        setFill(cs, color);
        cs.beginText();
        cs.setFont(font, size);
        // No static bold sans on the phone: fake it with a thin outline.
        if (bold && !serif) {
            setStroke(cs, color);
            cs.setLineWidth(size * 0.035f);
            cs.setRenderingMode(RenderingMode.FILL_STROKE);
        }
        cs.newLineAtOffset(crop.getLowerLeftX() + x, crop.getUpperRightY() - baseline);
        String[] rows = text.split("\n");
        for (int i = 0; i < rows.length; i++) {
            if (i > 0) cs.newLineAtOffset(0, -size * 1.2f);
            cs.showText(rows[i]);
        }
        cs.endText();
    }

    static void addStrokes(File in, File out, int pageIndex, List<Stroke> strokes) throws IOException {
        try (PDDocument doc = PDDocument.load(in)) {
            PDPage page = doc.getPage(pageIndex);
            PDRectangle crop = page.getCropBox();
            float x0 = crop.getLowerLeftX(), top = crop.getUpperRightY();
            try (PDPageContentStream cs = new PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true)) {
                for (Stroke s : strokes) {
                    if (s.points.isEmpty()) continue;
                    cs.saveGraphicsState();
                    if (s.highlight) {
                        PDExtendedGraphicsState gs = new PDExtendedGraphicsState();
                        gs.setStrokingAlphaConstant(0.35f);
                        cs.setGraphicsStateParameters(gs);
                    }
                    setStroke(cs, s.color);
                    cs.setLineWidth(s.width);
                    cs.setLineCapStyle(s.highlight ? 2 : 1);
                    cs.setLineJoinStyle(1);
                    PointF p0 = s.points.get(0);
                    cs.moveTo(x0 + p0.x, top - p0.y);
                    if (s.points.size() == 1) cs.lineTo(x0 + p0.x + 0.1f, top - p0.y);
                    for (int i = 1; i < s.points.size(); i++) {
                        PointF p = s.points.get(i);
                        cs.lineTo(x0 + p.x, top - p.y);
                    }
                    cs.stroke();
                    cs.restoreGraphicsState();
                }
            }
            doc.save(out);
        }
    }

    static void rotatePage(File in, File out, int pageIndex) throws IOException {
        try (PDDocument doc = PDDocument.load(in)) {
            PDPage page = doc.getPage(pageIndex);
            page.setRotation((page.getRotation() + 90) % 360);
            doc.save(out);
        }
    }

    static void deletePage(File in, File out, int pageIndex) throws IOException {
        try (PDDocument doc = PDDocument.load(in)) {
            if (doc.getNumberOfPages() <= 1) throw new IOException("last page");
            doc.removePage(pageIndex);
            doc.save(out);
        }
    }

    static void movePage(File in, File out, int from, int to) throws IOException {
        try (PDDocument doc = PDDocument.load(in)) {
            PDPage page = doc.getPage(from);
            doc.removePage(from);
            if (to >= doc.getNumberOfPages()) doc.addPage(page);
            else doc.getPages().insertBefore(page, doc.getPage(to));
            doc.save(out);
        }
    }

    /** Photos to an A4 PDF, one per page, JPEG-compressed so the file stays small. */
    static void fromImages(Context c, List<MediaItem> items, File out) throws IOException {
        try (PDDocument doc = new PDDocument()) {
            for (MediaItem m : items) {
                if (m.video) continue;
                Bitmap bmp = ImageDecoder.decodeBitmap(ImageDecoder.createSource(c.getContentResolver(), m.uri), (d, info, src) -> {
                    d.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                    int w = info.getSize().getWidth(), h = info.getSize().getHeight(), longest = Math.max(w, h);
                    if (longest > 2400) {
                        float k = 2400f / longest;
                        d.setTargetSize(Math.round(w * k), Math.round(h * k));
                    }
                });
                boolean landscape = bmp.getWidth() > bmp.getHeight();
                PDRectangle a4 = landscape ? new PDRectangle(PDRectangle.A4.getHeight(), PDRectangle.A4.getWidth()) : PDRectangle.A4;
                PDPage page = new PDPage(a4);
                doc.addPage(page);
                PDImageXObject img = JPEGFactory.createFromImage(doc, bmp, 0.85f);
                float margin = 18;
                float k = Math.min((a4.getWidth() - 2 * margin) / bmp.getWidth(), (a4.getHeight() - 2 * margin) / bmp.getHeight());
                float w = bmp.getWidth() * k, h = bmp.getHeight() * k;
                try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                    cs.drawImage(img, (a4.getWidth() - w) / 2, (a4.getHeight() - h) / 2, w, h);
                }
                bmp.recycle();
            }
            if (doc.getNumberOfPages() == 0) throw new IOException("no photos");
            doc.save(out);
        }
    }

    /** Writes a PDF into Documents/Галерея through MediaStore; no storage permission needed for our own files. */
    static Uri saveToDocuments(Context c, File file, String displayName) throws IOException {
        android.content.ContentValues v = new android.content.ContentValues();
        v.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, displayName);
        v.put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "application/pdf");
        v.put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOCUMENTS + "/Галерея");
        ContentResolver cr = c.getContentResolver();
        Uri uri = cr.insert(android.provider.MediaStore.Files.getContentUri(android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY), v);
        if (uri == null) throw new IOException("insert failed");
        try (OutputStream out = cr.openOutputStream(uri)) {
            copy(file, out);
        } catch (IOException | RuntimeException e) {
            cr.delete(uri, null, null);
            throw e;
        }
        return uri;
    }

    static void copy(File from, OutputStream out) throws IOException {
        if (out == null) throw new IOException("no output");
        try (InputStream in = new java.io.FileInputStream(from)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }

    // --- helpers ---

    private static PDFont font(PDDocument doc, String[] candidates) throws IOException {
        for (String path : candidates) {
            File f = new File(path);
            if (f.canRead()) return PDType0Font.load(doc, f);
        }
        for (String path : SANS) {
            File f = new File(path);
            if (f.canRead()) return PDType0Font.load(doc, f);
        }
        throw new IOException("no usable font");
    }

    private static void setFill(PDPageContentStream cs, int color) throws IOException {
        cs.setNonStrokingColor(((color >> 16) & 0xFF) / 255f, ((color >> 8) & 0xFF) / 255f, (color & 0xFF) / 255f);
    }

    private static void setStroke(PDPageContentStream cs, int color) throws IOException {
        cs.setStrokingColor(((color >> 16) & 0xFF) / 255f, ((color >> 8) & 0xFF) / 255f, (color & 0xFF) / 255f);
    }
}
