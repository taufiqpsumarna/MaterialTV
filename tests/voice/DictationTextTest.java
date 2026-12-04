package com.rampey.voice;

/** Language mapping and text clean-up for voice typing. */
public final class DictationTextTest {
    private static void equal(Object want, Object got, String what) {
        if (want == null ? got != null : !want.equals(got)) throw new AssertionError(what + ": want " + want + ", got " + got);
    }

    public static void main(String[] args) {
        // Gboard asks with Android's legacy code "in" for Indonesian.
        for (String tag : new String[]{"in", "in-ID", "in_ID", "id-ID", "ID", "id"}) equal("id", DictationText.language(tag), tag);
        for (String tag : new String[]{"en-US", "en_GB", "EN", "en"}) equal("en", DictationText.language(tag), tag);
        for (String tag : new String[]{null, "", "ja-JP", "ms-MY", "ind"}) equal(null, DictationText.language(tag), String.valueOf(tag));

        equal("putar lagu Coldplay", DictationText.clean(" putar lagu Coldplay. ", 2000), "short phrase loses its period");
        equal("One. Two three.", DictationText.clean("One. Two three.", 2000), "several sentences keep periods");
        equal("", DictationText.clean("Terima kasih.", 900), "silence invention dropped");
        equal("Terima kasih", DictationText.clean("Terima kasih.", 2500), "said for real when long enough");
        equal("", DictationText.clean("[Music]", 3000), "sound tag dropped");
        equal("", DictationText.clean("(musik)", 3000), "sound tag dropped (id)");
        System.out.println("DictationTextTest ok");
    }
}
