package cn.autoplay.replacement;

import android.content.SharedPreferences;

/** Options exposed by this edition, including when upgrading over the other UI. */
final class EditionPreferences {
    static final int DEFAULT_NIGHT_MODE = HeadlightNightMode.FOLLOW_HEADLIGHTS;

    private EditionPreferences() { }

    static String carLogo(SharedPreferences prefs) {
        // 覆盖安装也始终使用长安，不读取标准版保留的 OEM 选择。
        return CarLogoUpload.CHANGAN_PATH;
    }

    static boolean rebootAfterUpgrade(SharedPreferences prefs) {
        return true;
    }
}
