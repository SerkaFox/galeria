package home.gallery;

import android.content.Context;
import android.util.TypedValue;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;

final class Ui {
    static final Locale RU = new Locale("ru", "RU");

    private Ui() {
    }

    static int dp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics()));
    }

    static void toast(Context c, String s) {
        Toast.makeText(c, s, Toast.LENGTH_SHORT).show();
    }

    static String duration(long ms) {
        long s = ms / 1000, h = s / 3600, m = (s % 3600) / 60, sec = s % 60;
        return h > 0 ? String.format(Locale.US, "%d:%02d:%02d", h, m, sec) : String.format(Locale.US, "%d:%02d", m, sec);
    }

    static String size(long b) {
        if (b < 1024) return b + " Б";
        if (b < 1024 * 1024) return String.format(RU, "%.0f КБ", b / 1024f);
        if (b < 1024L * 1024 * 1024) return String.format(RU, "%.1f МБ", b / 1048576f);
        return String.format(RU, "%.2f ГБ", b / 1073741824f);
    }

    static String count(int n) {
        return String.format(RU, "%,d", n).replace(',', ' ');
    }

    /** "1 файл", "3 файла", "5 файлов". */
    static String files(int n) {
        int m10 = n % 10, m100 = n % 100;
        String w = m10 == 1 && m100 != 11 ? "файл" : m10 >= 2 && m10 <= 4 && (m100 < 12 || m100 > 14) ? "файла" : "файлов";
        return count(n) + " " + w;
    }

    static int dayKey(long t) {
        Calendar c = calendar(t);
        return c.get(Calendar.YEAR) * 1000 + c.get(Calendar.DAY_OF_YEAR);
    }

    static int monthKey(long t) {
        Calendar c = calendar(t);
        return c.get(Calendar.YEAR) * 100 + c.get(Calendar.MONTH);
    }

    static String dayTitle(long t) {
        Calendar now = Calendar.getInstance();
        int key = dayKey(t);
        if (key == dayKey(now.getTimeInMillis())) return "Сегодня";
        now.add(Calendar.DAY_OF_YEAR, -1);
        if (key == dayKey(now.getTimeInMillis())) return "Вчера";
        boolean thisYear = calendar(t).get(Calendar.YEAR) == Calendar.getInstance().get(Calendar.YEAR);
        return capitalize(new SimpleDateFormat(thisYear ? "EEE, d MMMM" : "d MMMM yyyy", RU).format(new Date(t)));
    }

    static String monthTitle(long t) {
        return capitalize(new SimpleDateFormat("LLLL yyyy", RU).format(new Date(t)));
    }

    static String fullDate(long t) {
        return new SimpleDateFormat("d MMMM yyyy, HH:mm", RU).format(new Date(t));
    }

    static String capitalize(String s) {
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private static Calendar calendar(long t) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(t);
        return c;
    }
}
