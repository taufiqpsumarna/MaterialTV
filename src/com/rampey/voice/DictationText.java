package com.rampey.voice;

import java.util.Locale;
import java.util.Set;

/** Voice typing's language mapping and text clean-up (plain Java, tested off the device). */
final class DictationText {
    // Whisper's well-known inventions on silence or noise (subtitle credits in its training data).
    private static final Set<String> HALLUCINATIONS = Set.of(
            "terima kasih", "terima kasih telah menonton", "terima kasih sudah menonton", "terima kasih banyak",
            "sampai jumpa", "thank you", "thanks for watching", "thank you for watching", "thank you very much",
            "you", "bye");

    private DictationText() {
    }

    /** "en-US" -> "en", "in"/"in-ID"/"id-ID" -> "id" (Android's legacy code for Indonesian); null if unsupported. */
    static String language(String tag) {
        if (tag == null) return null;
        String p = tag.trim().replace('_', '-').toLowerCase(Locale.ROOT);
        int dash = p.indexOf('-');
        if (dash >= 0) p = p.substring(0, dash);
        if (p.equals("in") || p.equals("id")) return "id";
        if (p.equals("en")) return "en";
        return null;
    }

    /** Text fit for a text field: trimmed; a short phrase loses its final period; known silence inventions dropped. */
    static String clean(String text, long speechMs) {
        String t = text == null ? "" : text.trim();
        if (t.matches("^[\\[(*♪].*[\\])*♪]$")) return "";   // "[Music]", "(musik)", "*applause*"
        String key = t.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N} ]", "").trim().replaceAll("\\s+", " ");
        if (speechMs < 1500 && HALLUCINATIONS.contains(key)) return "";
        if (t.endsWith(".") && t.indexOf('.') == t.length() - 1 && t.split("\\s+").length <= 8)
            t = t.substring(0, t.length() - 1);
        return t;
    }
}
