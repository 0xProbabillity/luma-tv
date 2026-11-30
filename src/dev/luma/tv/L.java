package dev.luma.tv;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Luma's languages. The interface is written in English and the English text is the key: L.t("Settings") is the
 *  translation in the language Luma speaks, or the English itself where a translation is missing. Translations live
 *  in res/raw/i18n_<code>.txt, one file per language, written by tools/i18n.py from tools/i18n/<code>.json. A value is a string, or for
 *  plurals an object of CLDR categories (zero, one, two, few, many, other).
 *
 *  Plain Java apart from Lang (the Android side), so Season and its tests run off the TV. */
final class L {
    private L() {}

    /** Settings → Language, in the order Android lists languages: by their own names. */
    static final String[] CODES = {"cs", "de", "en", "es", "fr", "it", "nl", "pl", "pt-BR", "pt-PT", "tr", "el", "ru", "uk", "ar", "hi", "th", "ja", "zh-CN"};
    static final String[] NAMES = {"Čeština", "Deutsch", "English", "Español", "Français", "Italiano", "Nederlands", "Polski", "Português (Brasil)",
        "Português (Portugal)", "Türkçe", "Ελληνικά", "Русский", "Українська", "العربية", "हिन्दी", "ไทย", "日本語", "简体中文"};

    private static volatile Map<String, Object> table = Collections.emptyMap();
    private static volatile String code = "en";
    private static volatile boolean rtl;
    /** English strings asked for while another language was on and that have no translation: QA (dumpsys). */
    static final Set<String> missing = Collections.synchronizedSet(new LinkedHashSet<>());

    /** The language Luma speaks: one of CODES. */
    static String code() { return code; }
    static boolean english() { return code.equals("en"); }
    /** Arabic: the interface is mirrored. */
    static boolean rtl() { return rtl; }
    /** +1 for the key that moves forward along a row (Right, or Left when the interface is mirrored), -1 for back. */
    static int forward(int dpadRight) { return rtl ? -dpadRight : dpadRight; }

    static void use(String language, Map<String, Object> translations) {
        code = language; rtl = language.equals("ar");
        table = translations == null ? Collections.<String, Object>emptyMap() : translations;
        missing.clear();
    }

    /** The closest of CODES to a locale, or null when Luma doesn't speak it. */
    static String match(Locale locale) {
        if (locale == null) return null;
        String lang = locale.getLanguage(), country = locale.getCountry();
        if (lang.equals("pt")) return country.equals("BR") ? "pt-BR" : "pt-PT";
        if (lang.equals("zh")) return "zh-CN";
        if (lang.equals("iw")) return null;
        for (String c : CODES) if (c.equals(lang)) return c;
        return null;
    }

    /** The translation of an English text; text that isn't a plain String (L.v) is shown as it is. */
    static CharSequence t(CharSequence text) {
        if (!(text instanceof String)) return text;
        return t((String) text);
    }
    /** A key may carry a context after "@@" ("Clear@@weather"): it is never shown, in English or as a fallback. */
    static String t(String text) {
        if (text == null || text.isEmpty()) return text;
        if (english()) return text.indexOf('@') < 0 ? text : plain(text);
        Object value = table.get(text);
        if (value instanceof String) return (String) value;
        if (value instanceof Map) { Object other = ((Map<?, ?>) value).get("other"); if (other instanceof String) return (String) other; }
        if (missing.size() < 400 && looksLikeWords(text)) missing.add(text);
        return plain(text);
    }
    private static String plain(String text) { int at = text.indexOf("@@"); return at < 0 ? text : text.substring(0, at); }
    /** A translated pattern with {0}, {1}… replaced by the arguments, which are inserted as they are. */
    static String f(String pattern, Object... args) { return fill(t(pattern), args); }
    /** QA: every translation. Translations pass through t() again on their way to the screen; they aren't missing. */
    static java.util.HashSet<String> translations() { java.util.HashSet<String> out = new java.util.HashSet<>(); for (Object v : table.values()) if (v instanceof String) out.add((String) v); return out; }
    /** A plural's forms by CLDR category, or null when the text isn't a translated plural (the phone page). */
    @SuppressWarnings("unchecked") static Map<String, String> forms(String other) { Object v = table.get(other); return v instanceof Map ? (Map<String, String>) v : null; }
    /** A count: one is the English singular ("1 day left"), other the plural with {0} ("{0} days left"). */
    static String p(long n, String one, String other, Object... more) {
        Object[] args = new Object[more.length + 1]; args[0] = n; System.arraycopy(more, 0, args, 1, more.length);
        if (english() || !table.containsKey(other)) {
            if (!english() && missing.size() < 400) missing.add(other);
            return fill(n == 1 ? one : other, args);
        }
        Object value = table.get(other);
        if (value instanceof String) return fill((String) value, args);
        Map<?, ?> forms = (Map<?, ?>) value;
        Object chosen = forms.get(category(code, n));
        if (!(chosen instanceof String)) chosen = forms.get("other");
        return fill(chosen instanceof String ? (String) chosen : other, args);
    }
    /** A D-pad key as the mirrored interface means it: Left and Right swap in Arabic, so code written for a
     *  left-to-right screen moves the right way on a mirrored one. */
    static int mirror(int keyCode) { return !rtl ? keyCode : keyCode == 21 ? 22 : keyCode == 22 ? 21 : keyCode; }
    /** "A, B and C" in the language, each item translated. */
    static String list(java.util.List<String> items) {
        if (items.isEmpty()) return "";
        String out = t(items.get(0));
        for (int i = 1; i < items.size(); i++) out = f(i == items.size() - 1 ? "{0} and {1}" : "{0}, {1}", out, t(items.get(i)));
        return out;
    }
    /** Text shown as it is, never looked up: names of apps, songs, cities and people. */
    static CharSequence v(String text) { return text == null ? null : new Verbatim(text); }

    static String fill(String pattern, Object... args) {
        if (args.length == 0 || pattern.indexOf('{') < 0) return pattern;
        StringBuilder b = new StringBuilder(pattern.length() + 16);
        for (int i = 0; i < pattern.length(); i++) {
            char c = pattern.charAt(i);
            if (c == '{' && i + 2 < pattern.length() && pattern.charAt(i + 2) == '}' && Character.isDigit(pattern.charAt(i + 1))) {
                int k = pattern.charAt(i + 1) - '0';
                if (k < args.length) {
                    // Mirrored: a value with no letters ("-2°", "18:30") is isolated left to right, or the minus or the
                    // colon would move to the other side of the number.
                    String a = String.valueOf(args[k]);boolean letters = false;
                    for (int j = 0; j < a.length() && !letters; j++) letters = Character.isLetter(a.charAt(j));
                    if (rtl && !letters && !a.isEmpty()) b.append('\u2066').append(a).append('\u2069'); else b.append(a);
                    i += 2; continue;
                }
            }
            b.append(c);
        }
        return b.toString();
    }

    /** CLDR plural categories for whole numbers. */
    static String category(String language, long n) {
        long a = Math.abs(n), m10 = a % 10, m100 = a % 100;
        switch (language) {
            case "ja": case "zh-CN": case "th": return "other";
            case "fr": case "pt-BR": case "hi": return a <= 1 ? "one" : "other";
            case "ru": case "uk":
                if (m10 == 1 && m100 != 11) return "one";
                if (m10 >= 2 && m10 <= 4 && (m100 < 12 || m100 > 14)) return "few";
                return "many";
            case "pl":
                if (a == 1) return "one";
                if (m10 >= 2 && m10 <= 4 && (m100 < 12 || m100 > 14)) return "few";
                return "many";
            case "cs": return a == 1 ? "one" : a >= 2 && a <= 4 ? "few" : "other";
            case "ar":
                if (a == 0) return "zero";
                if (a == 1) return "one";
                if (a == 2) return "two";
                if (m100 >= 3 && m100 <= 10) return "few";
                if (m100 >= 11) return "many";
                return "other";
            default: return a == 1 ? "one" : "other";
        }
    }
    private static boolean looksLikeWords(String s) {
        int letters = 0;
        for (int i = 0; i < s.length() && letters < 2; i++) if (s.charAt(i) < 128 && Character.isLetter(s.charAt(i))) letters++;
        return letters >= 2;
    }
    /** A string that is not a String, so t() leaves it alone. */
    private static final class Verbatim implements CharSequence {
        final String s;
        Verbatim(String s) { this.s = s; }
        public int length() { return s.length(); }
        public char charAt(int i) { return s.charAt(i); }
        public CharSequence subSequence(int a, int b) { return new Verbatim(s.substring(a, b)); }
        @Override public String toString() { return s; }
    }
}
