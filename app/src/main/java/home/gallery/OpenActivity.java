package home.gallery;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;

import java.io.InputStream;
import java.util.Locale;

/**
 * Invisible entry point for "Open with…" and "Share to…" from other apps. Files often arrive as
 * application/octet-stream (WhatsApp, Telegram, browsers do this for RAR), so the real type is
 * sniffed from the first bytes and the file is handed to the right screen.
 */
public class OpenActivity extends Activity {
    private static final String TAG = "Open";

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        Uri uri = getIntent().getData();
        if (uri == null && Intent.ACTION_SEND.equals(getIntent().getAction())) {
            uri = getIntent().getParcelableExtra(Intent.EXTRA_STREAM);
        }
        if (uri == null) {
            finish();
            return;
        }
        Class<?> target = null;
        try {
            target = route(uri);
        } catch (SecurityException e) {
            Ui.toast(this, "Нет доступа к файлу");
        }
        if (target != null) {
            // Same app, same task: the caller's grant already covers the target screen.
            startActivity(new Intent(Intent.ACTION_VIEW).setClass(this, target).setDataAndType(uri, getIntent().getType()));
        }
        finish();
    }

    private Class<?> route(Uri uri) {
        String type = getIntent().getType();
        if (type == null) type = getContentResolver().getType(uri);
        String name = MediaRepo.single(this, uri, type).name;
        String n = name == null ? "" : name.toLowerCase(Locale.ROOT);
        byte[] head = head(uri);

        if (startsWith(head, "%PDF".getBytes())) return PdfActivity.class;
        if (startsWith(head, new byte[]{'R', 'a', 'r', '!'})
                || startsWith(head, new byte[]{'7', 'z', (byte) 0xBC, (byte) 0xAF, 0x27, 0x1C})
                || startsWith(head, new byte[]{0x1F, (byte) 0x8B})) {
            return ArchiveActivity.class;
        }
        if (startsWith(head, new byte[]{'P', 'K', 3, 4}) || startsWith(head, new byte[]{'P', 'K', 5, 6})) {
            // Office files, APKs and e-books are ZIPs too, but nobody wants to browse those as archives.
            if (n.matches(".*\\.(docx|xlsx|pptx|odt|ods|apk|epub|jar)$")) return unsupported(name);
            return ArchiveActivity.class;
        }
        if (type != null && type.startsWith("image/")) return ViewerActivity.class;
        if (type != null && type.startsWith("video/")) return VideoActivity.class;
        if (TextActivity.isText(n, type) || looksLikeText(head)) return TextActivity.class;
        return unsupported(name);
    }

    private Class<?> unsupported(String name) {
        Ui.toast(this, "Галерея не умеет открывать «" + name + "»");
        return null;
    }

    private byte[] head(Uri uri) {
        byte[] b = new byte[512];
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            if (in == null) return new byte[0];
            int n = in.read(b);
            if (n <= 0) return new byte[0];
            byte[] out = new byte[n];
            System.arraycopy(b, 0, out, 0, n);
            return out;
        } catch (SecurityException e) {
            throw e;
        } catch (Exception e) {
            Log.w(TAG, "cannot read " + uri, e);
            return new byte[0];
        }
    }

    private static boolean startsWith(byte[] data, byte[] prefix) {
        if (data.length < prefix.length) return false;
        for (int i = 0; i < prefix.length; i++) if (data[i] != prefix[i]) return false;
        return true;
    }

    /** No NUL bytes and almost no control characters: a text file in any 8-bit or UTF-8 encoding. */
    private static boolean looksLikeText(byte[] head) {
        if (head.length == 0) return false;
        int bad = 0;
        for (byte x : head) {
            int c = x & 0xFF;
            if (c == 0) return false;
            if (c < 0x20 && c != '\n' && c != '\r' && c != '\t') bad++;
        }
        return bad * 20 < head.length;
    }
}
