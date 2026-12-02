package com.superboyyy.mosinputglass.doubao;

import java.util.LinkedHashMap;
import java.util.Map;

/** HyperOS 豆包专用模块的设置项。 */
final class Config {
    static final String PREFS = "settings";

    static final String ENABLE = "enable";
    static final String SKIP = "skip";
    static final String KEY_ALPHA = "keyalpha";
    static final String RADIUS = "radius";
    static final String KEY_STYLE = "keystyle";
    static final String KEY_RADIUS = "keyradius";
    static final String COMPOSE_DY_DOUBAO = "composedy_db";
    static final String KEY_DARK = "keydark";
    static final String KEY_LIGHT = "keylight";
    static final String LOGO = "logo";
    static final String DOUBAO_WE_FONT = "db_wefont";
    static final String EDGE = "edge";
    static final String RESTART_IME = "restart_ime";

    static final String PKG_DOUBAO = "com.bytedance.android.doubaoime";
    static final String PKG_WECHAT = "com.tencent.wetype";
    static final String WE_FONT = "we_font";
    static final String WE_FONT_SRC = "we_font_src";
    static final String WE_FONT_ASSET = "fonts/WE-Regular.ttf";

    // HyperOS 液态玻璃不可用时，保留原项目的普通模糊兜底。
    static final String BG_ALPHA = "bgalpha";
    static final String BG_DARK = "bgdark";
    static final String BG_LIGHT = "bglight";
    static final String BLUR = "blur";

    static final Map<String, String> DEFAULTS = map(
            ENABLE, "1",
            SKIP, "1",
            KEY_ALPHA, "1",
            RADIUS, "22",
            KEY_STYLE, "ios",
            KEY_RADIUS, "8",
            COMPOSE_DY_DOUBAO, "0",
            KEY_DARK, "0.16",
            KEY_LIGHT, "1",
            LOGO, "xiaomi",
            DOUBAO_WE_FONT, "0",
            EDGE, "1",
            BG_ALPHA, "0.6",
            BG_DARK, "#191919",
            BG_LIGHT, "#CDCFD8",
            BLUR, "60");

    static String def(String key) {
        String value = DEFAULTS.get(key);
        return value == null ? "" : value;
    }

    private static Map<String, String> map(String... values) {
        Map<String, String> result = new LinkedHashMap<>();
        for (int i = 0; i + 1 < values.length; i += 2) result.put(values[i], values[i + 1]);
        return result;
    }

    private Config() {}
}
