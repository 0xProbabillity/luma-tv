package dev.luma.tv;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.os.LocaleList;
import android.widget.TextView;
import android.widget.Toast;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** The Android side of L: which language Luma speaks (Settings → Language, else the TV's own languages), its
 *  translations from res/raw, the locale for dates and the mirrored layout for Arabic. */
final class Lang {
    private Lang() {}
    /** Settings → Language: a code from L.CODES, or "" to follow the TV. */
    static final String KEY = "ui_language";
    private static String loaded;
    /** How long the last language took to load (QA, dumpsys). */
    static long loadMicros;
    private static Locale locale = Locale.ENGLISH;

    static String chosen(Context c) { return prefs(c).getString(KEY, ""); }
    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences("luma", Context.MODE_PRIVATE); }

    /** The TV's preferred language that Luma speaks, else English. */
    static String system() {
        LocaleList list = Resources.getSystem().getConfiguration().getLocales();
        for (int i = 0; i < list.size(); i++) { String code = L.match(list.get(i)); if (code != null) return code; }
        return "en";
    }
    static String resolved(Context c) { String pick = chosen(c); return pick.isEmpty() ? system() : pick; }

    /** Loads the language once, and again when Settings or the TV changes it. Safe from any thread. */
    static synchronized void init(Context context) {
        String code = resolved(context);
        if (code.equals(loaded)) return;
        long started = android.os.SystemClock.elapsedRealtimeNanos();
        Map<String, Object> table = code.equals("en") ? null : read(context, code);
        loadMicros = (android.os.SystemClock.elapsedRealtimeNanos() - started) / 1000;
        locale = Locale.forLanguageTag(code);
        // Dates in the language, with Western digits and the Gregorian calendar everywhere: the clock, the countdown
        // and the weather days stay consistent with the rest of the TV's numbers.
        Locale formats = new Locale.Builder().setLocale(locale).setUnicodeLocaleKeyword("nu", "latn").setUnicodeLocaleKeyword("ca", "gregory").build();
        Locale.setDefault(Locale.Category.FORMAT, formats);
        Locale.setDefault(Locale.Category.DISPLAY, locale);
        L.use(code, table);
        loaded = code;
    }
    /** The locale of Luma's language, for dates. */
    static Locale locale() { return Locale.getDefault(Locale.Category.FORMAT); }

    /** The activity's context in Luma's language: its resources and its layout direction (mirrored for Arabic). */
    static Context wrap(Context base) {
        init(base);
        Configuration config = new Configuration(base.getResources().getConfiguration());
        Locale ui = Locale.forLanguageTag(L.code());
        config.setLocale(ui); config.setLayoutDirection(ui);
        return base.createConfigurationContext(config);
    }

    private static Map<String, Object> read(Context context, String code) {
        HashMap<String, Object> out = new HashMap<>(1024);
        int id = context.getResources().getIdentifier("i18n_" + code.toLowerCase(Locale.ROOT).replace('-', '_'), "raw", context.getPackageName());
        if (id == 0) return out;
        // tools/i18n.py writes a flat file that reads in a few milliseconds on a TV stick, with no JSON parsing:
        // key US value RS, and for plurals a value of GS category FS text GS category FS text…
        try (InputStream in = context.getResources().openRawResource(id)) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream(); byte[] buf = new byte[32768]; int n;
            while ((n = in.read(buf)) > 0) bytes.write(buf, 0, n);
            String all = new String(bytes.toByteArray(), StandardCharsets.UTF_8);
            int at = 0, length = all.length();
            while (at < length) {
                int end = all.indexOf('\u001E', at); if (end < 0) end = length;
                int split = all.indexOf('\u001F', at);
                if (split > at && split < end) {
                    String key = all.substring(at, split), value = all.substring(split + 1, end);
                    if (!value.isEmpty() && value.charAt(0) == '\u001D') {
                        HashMap<String, String> forms = new HashMap<>();
                        for (String form : value.substring(1).split("\u001D")) { int c = form.indexOf('\u001C'); if (c > 0) forms.put(form.substring(0, c), form.substring(c + 1)); }
                        out.put(key, forms);
                    } else out.put(key, value);
                }
                at = end + 1;
            }
        } catch (Exception ignored) { /* a broken file falls back to English */ }
        return out;
    }

    /** A TextView that shows every English text it is given in Luma's language. Text that doesn't fit its box (a
     *  longer translation) first shrinks a little, down to 84% in small steps, and only then is cut with "…". */
    static TextView text(Context c) {
        return new TextView(c) {
            float base, scale = 1;
            @Override public void setText(CharSequence text, BufferType type) {
                if (scale != 1 && base > 0) { scale = 1; super.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, base); }
                CharSequence shown = L.t(text);
                // Mirrored: every paragraph reads right to left (the TV's own locale may be English, so the direction is
                // set, not inferred), and a Latin name lines up on the right like Arabic text. Text with no letters (a
                // clock, "-1°") is isolated left to right inside it, the way numbers are read, still aligned on the right.
                if (L.rtl()) {
                    setTextDirection(TEXT_DIRECTION_RTL);
                    if (shown != null && shown.length() > 0 && !letters(shown) && shown.charAt(0) != '\u2066') shown = "\u2066" + shown + "\u2069";
                }
                super.setText(shown, type);
            }
            @Override public void setTextSize(int unit, float size) { super.setTextSize(unit, size); base = getTextSize(); scale = 1; }
            @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
                super.onLayout(changed, l, t, r, b);
                if (scale <= .85f || getLayoutParams() == null || getLayoutParams().width < 0 && getLayoutParams().height < 0) return;
                android.text.Layout layout = getLayout(); if (layout == null || base <= 0) return;
                boolean over = layout.getHeight() > getHeight() - getCompoundPaddingTop() - getCompoundPaddingBottom() + 1;
                int room = getWidth() - getCompoundPaddingLeft() - getCompoundPaddingRight();
                for (int i = 0; i < layout.getLineCount() && !over; i++) over = layout.getEllipsisCount(i) > 0 || layout.getLineCount() == 1 && layout.getLineWidth(i) > room + 1;
                if (!over) return;
                scale = Math.max(.84f, scale - .04f); final float size = base * scale;
                post(() -> super.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, size));
            }
        };
    }
    private static boolean letters(CharSequence s) {
        if (s == null) return false;
        for (int i = 0; i < s.length(); i++) if (Character.isLetter(s.charAt(i))) return true;
        return false;
    }
    static void toast(Context c, String english) { Toast.makeText(c, L.t(english), Toast.LENGTH_SHORT).show(); }
}
