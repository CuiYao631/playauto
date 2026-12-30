package cn.autoplay.replacement;

import org.json.JSONObject;

import java.util.EnumMap;

/** 主线程持有的本次连接信息。CMD 25 会分多次上报，手机信息可能早于 CMD 2。 */
final class BoxDetails {
    enum Field {
        HARDWARE("硬件版本", "hwVersion"),
        CPU("CPU 温度", "cpuTemp"),
        CHANNEL("Wi-Fi 信道", "WiFiChannel"),
        PHONE("手机型号", "MDModel"),
        SYSTEM("手机系统版本", "MDOSVersion"),
        CARPLAY("CarPlay 协议版本", "MDLinkVersion");

        final String label;
        final String key;

        Field(String label, String key) {
            this.label = label;
            this.key = key;
        }
    }

    private final EnumMap<Field, String> values = new EnumMap<>(Field.class);
    private String linkType = "";

    String display(Field field) {
        String value = values.get(field);
        return value == null ? "未上报" : value;
    }

    boolean update(JSONObject report, String uuid, String productType) {
        boolean changed = false;
        if (different(uuid, read(report, "uuid")) || different(productType, read(report, "productType"))) {
            clear();
            changed = true;
        }
        String type = read(report, "MDLinkType");
        if (different(linkType, type) || different(values.get(Field.PHONE), read(report, "MDModel"))) {
            clearPhone();
            changed = true;
        }
        if (!type.isEmpty()) linkType = type;
        for (Field field : Field.values()) {
            String value = read(report, field.key);
            if (value.isEmpty()) continue;
            if (field == Field.CARPLAY && !linkType.isEmpty() && !"CarPlay".equalsIgnoreCase(linkType)) {
                continue;
            }
            if (field == Field.CHANNEL && !value.matches("[1-9][0-9]{0,2}")) continue;
            if (field == Field.CPU) {
                if (!value.matches("-?[0-9]{1,3}(\\.[0-9]+)?")) continue;
                value += " °C";
            }
            if (!value.equals(values.put(field, value))) changed = true;
        }
        return changed;
    }

    private static String read(JSONObject report, String key) {
        Object raw = report.opt(key);
        if (!(raw instanceof String) && !(raw instanceof Number)) return "";
        String value = raw.toString().trim();
        if (value.length() > 64 || "null".equalsIgnoreCase(value)) return "";
        return value.replaceAll("\\p{Cntrl}+", " ").trim();
    }

    private static boolean different(String previous, String next) {
        return previous != null && !previous.isEmpty() && !next.isEmpty() && !previous.equalsIgnoreCase(next);
    }

    void clearPhone() {
        linkType = "";
        values.remove(Field.PHONE);
        values.remove(Field.SYSTEM);
        values.remove(Field.CARPLAY);
    }

    void clear() {
        clearPhone();
        values.clear();
    }

    void appendDiagnostics(StringBuilder text) {
        for (Field field : Field.values()) {
            text.append('\n').append(field.label).append('：').append(display(field));
        }
    }
}
