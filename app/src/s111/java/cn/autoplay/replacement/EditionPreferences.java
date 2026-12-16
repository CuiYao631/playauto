package cn.autoplay.replacement;

import android.content.SharedPreferences;

/** Options exposed by this edition, including when upgrading over the other UI. */
final class EditionPreferences {
    private EditionPreferences() { }

    static String carLogo(SharedPreferences prefs) {
        return CarLogoUpload.DEFAULT_PATH;
    }

    static boolean rebootAfterUpgrade(SharedPreferences prefs) {
        return true;
    }
}
