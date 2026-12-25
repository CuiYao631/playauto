package cn.autoplay.replacement;

import android.content.SharedPreferences;

/** Options exposed by this edition, including when upgrading over the other UI. */
final class EditionPreferences {
    static final int DEFAULT_NIGHT_MODE = HeadlightNightMode.FOLLOW_PHONE;

    private EditionPreferences() { }

    static String carLogo(SharedPreferences prefs) {
        return prefs.getString("CarPlayOEMIconPath", CarLogoUpload.DEFAULT_PATH);
    }

    static boolean rebootAfterUpgrade(SharedPreferences prefs) {
        return prefs.getBoolean("reboot_after_upgrade", true);
    }
}
