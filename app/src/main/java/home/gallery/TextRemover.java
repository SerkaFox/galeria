package home.gallery;

import android.graphics.RectF;
import android.util.Log;

import com.tom_roush.pdfbox.contentstream.operator.Operator;
import com.tom_roush.pdfbox.cos.COSArray;
import com.tom_roush.pdfbox.cos.COSBase;
import com.tom_roush.pdfbox.cos.COSFloat;
import com.tom_roush.pdfbox.cos.COSName;
import com.tom_roush.pdfbox.cos.COSNumber;
import com.tom_roush.pdfbox.cos.COSString;
import com.tom_roush.pdfbox.pdfparser.PDFStreamParser;
import com.tom_roush.pdfbox.pdfwriter.ContentStreamWriter;
import com.tom_roush.pdfbox.pdmodel.PDDocument;
import com.tom_roush.pdfbox.pdmodel.PDPage;
import com.tom_roush.pdfbox.pdmodel.PDResources;
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle;
import com.tom_roush.pdfbox.pdmodel.common.PDStream;
import com.tom_roush.pdfbox.pdmodel.font.PDFont;
import com.tom_roush.pdfbox.util.Matrix;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * Deletes the text-showing operators whose glyphs start inside a box, by walking the page's
 * content stream with a small text-state interpreter. Each deleted show is replaced by an
 * equivalent empty move (a TJ with only a kerning number), so text after it on the same line keeps
 * its exact position.
 */
final class TextRemover {
    private static final String TAG = "TextRemover";

    private TextRemover() {
    }

    /** @param box top-left-origin box in points, relative to the crop box. Returns how many shows were removed. */
    static int remove(PDDocument doc, PDPage page, RectF box) {
        try {
            return run(doc, page, box);
        } catch (Exception e) {
            Log.w(TAG, "could not edit content stream", e);
            return 0;
        }
    }

    private static int run(PDDocument doc, PDPage page, RectF box) throws IOException {
        PDRectangle crop = page.getCropBox();
        float left = crop.getLowerLeftX() + box.left - 1, right = crop.getLowerLeftX() + box.right;
        float top = crop.getUpperRightY() - box.top + 1, bottom = crop.getUpperRightY() - box.bottom - 1;

        PDFStreamParser parser = new PDFStreamParser(page);
        parser.parse();
        List<Object> tokens = parser.getTokens();
        PDResources resources = page.getResources();

        Deque<Matrix> stack = new ArrayDeque<>();
        Matrix ctm = new Matrix();
        Matrix tm = new Matrix(), tlm = new Matrix();
        PDFont font = null;
        float fontSize = 0, leading = 0, charSpacing = 0, wordSpacing = 0, hScale = 1, rise = 0;
        int removed = 0;

        List<Object> out = new ArrayList<>(tokens.size());
        List<COSBase> operands = new ArrayList<>();
        for (Object token : tokens) {
            if (!(token instanceof Operator)) {
                operands.add((COSBase) token);
                continue;
            }
            String op = ((Operator) token).getName();
            boolean drop = false;
            switch (op) {
                case "q":
                    stack.push(ctm.clone());
                    break;
                case "Q":
                    if (!stack.isEmpty()) ctm = stack.pop();
                    break;
                case "cm":
                    if (operands.size() == 6) ctm = matrix(operands).multiply(ctm);
                    break;
                case "BT":
                    tm = new Matrix();
                    tlm = new Matrix();
                    break;
                case "Tf":
                    if (operands.size() == 2 && operands.get(0) instanceof COSName && resources != null) {
                        font = resources.getFont((COSName) operands.get(0));
                        fontSize = num(operands.get(1));
                    }
                    break;
                case "Tc":
                    charSpacing = num(operands.get(0));
                    break;
                case "Tw":
                    wordSpacing = num(operands.get(0));
                    break;
                case "Tz":
                    hScale = num(operands.get(0)) / 100f;
                    break;
                case "TL":
                    leading = num(operands.get(0));
                    break;
                case "Ts":
                    rise = num(operands.get(0));
                    break;
                case "Td":
                case "TD":
                    if (operands.size() == 2) {
                        float tx = num(operands.get(0)), ty = num(operands.get(1));
                        if (op.equals("TD")) leading = -ty;
                        tlm = Matrix.getTranslateInstance(tx, ty).multiply(tlm);
                        tm = tlm.clone();
                    }
                    break;
                case "Tm":
                    if (operands.size() == 6) {
                        tlm = matrix(operands);
                        tm = tlm.clone();
                    }
                    break;
                case "T*":
                    tlm = Matrix.getTranslateInstance(0, -leading).multiply(tlm);
                    tm = tlm.clone();
                    break;
                case "Tj":
                case "TJ":
                case "'":
                case "\"": {
                    if (op.equals("'") || op.equals("\"")) {
                        if (op.equals("\"") && operands.size() == 3) {
                            wordSpacing = num(operands.get(0));
                            charSpacing = num(operands.get(1));
                        }
                        tlm = Matrix.getTranslateInstance(0, -leading).multiply(tlm);
                        tm = tlm.clone();
                    }
                    COSBase text = operands.isEmpty() ? null : operands.get(operands.size() - 1);
                    Matrix at = Matrix.getTranslateInstance(0, rise).multiply(tm).multiply(ctm);
                    float x = at.getTranslateX(), y = at.getTranslateY();
                    float advance = advance(text, font, fontSize, charSpacing, wordSpacing, hScale);
                    if (x >= left && x <= right && y >= bottom && y <= top && font != null && fontSize != 0) {
                        // Keep the pen movement, drop the glyphs.
                        if (op.equals("'")) out.add(Operator.getOperator("T*"));
                        if (op.equals("\"") && operands.size() == 3) {
                            out.add(operands.get(0));
                            out.add(Operator.getOperator("Tw"));
                            out.add(operands.get(1));
                            out.add(Operator.getOperator("Tc"));
                            out.add(Operator.getOperator("T*"));
                        }
                        COSArray move = new COSArray();
                        move.add(new COSFloat(-advance * 1000f / (fontSize * hScale)));
                        out.add(move);
                        out.add(Operator.getOperator("TJ"));
                        drop = true;
                        removed++;
                    }
                    tm = Matrix.getTranslateInstance(advance, 0).multiply(tm);
                    break;
                }
                default:
                    break;
            }
            if (!drop) {
                out.addAll(operands);
                out.add(token);
            }
            operands.clear();
        }
        out.addAll(operands);
        if (removed == 0) return 0;
        PDStream stream = new PDStream(doc);
        try (OutputStream os = stream.createOutputStream(COSName.FLATE_DECODE)) {
            new ContentStreamWriter(os).writeTokens(out);
        }
        page.setContents(stream);
        return removed;
    }

    /** Horizontal advance of a show operand in text space (before the text matrix). */
    private static float advance(COSBase text, PDFont font, float fontSize, float charSpacing, float wordSpacing, float hScale)
            throws IOException {
        if (text == null || font == null) return 0;
        float tx = 0;
        if (text instanceof COSString) {
            tx = stringAdvance(((COSString) text).getBytes(), font, fontSize, charSpacing, wordSpacing);
        } else if (text instanceof COSArray) {
            for (COSBase part : (COSArray) text) {
                if (part instanceof COSString) {
                    tx += stringAdvance(((COSString) part).getBytes(), font, fontSize, charSpacing, wordSpacing);
                } else if (part instanceof COSNumber) {
                    tx -= ((COSNumber) part).floatValue() / 1000f * fontSize;
                }
            }
        }
        return tx * hScale;
    }

    private static float stringAdvance(byte[] bytes, PDFont font, float fontSize, float charSpacing, float wordSpacing)
            throws IOException {
        float tx = 0;
        ByteArrayInputStream in = new ByteArrayInputStream(bytes);
        while (in.available() > 0) {
            int before = in.available();
            int code = font.readCode(in);
            int used = before - in.available();
            float w = font.getDisplacement(code).getX();
            tx += w * fontSize + charSpacing;
            // Word spacing applies to the single-byte code 32 only.
            if (used == 1 && code == 32) tx += wordSpacing;
        }
        return tx;
    }

    private static Matrix matrix(List<COSBase> o) {
        return new Matrix(num(o.get(0)), num(o.get(1)), num(o.get(2)), num(o.get(3)), num(o.get(4)), num(o.get(5)));
    }

    private static float num(COSBase b) {
        return b instanceof COSNumber ? ((COSNumber) b).floatValue() : 0;
    }
}
