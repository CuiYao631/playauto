package cn.autoplay.replacement;

enum BoxModel {
    CCPA("CPC200-CCPA"),
    CCPW("CPC200-CCPW"),
    UNKNOWN("未知型号");

    private static final int VERSION_LENGTH = 15;

    final String label;

    BoxModel(String label) {
        this.label = label;
    }

    /** 优先使用 CMD 25 的产品型号。仅在未上报型号时兼容旧固件的 CMD 204 版本表。 */
    static BoxModel resolve(String productType, String firmwareVersion) {
        String type = productType == null ? "" : productType.trim();
        if (type.isEmpty()) return fromFirmwareVersion(firmwareVersion);
        if ("A15W".equalsIgnoreCase(type)) return CCPA;
        if ("Auto_Box".equalsIgnoreCase(type)) return CCPW;
        return UNKNOWN;
    }

    private static BoxModel fromFirmwareVersion(String firmwareVersion) {
        if (firmwareVersion == null) return UNKNOWN;
        String version = firmwareVersion.trim();
        if (version.length() < VERSION_LENGTH) return UNKNOWN;

        // CMD 204 reports the version before the hardware/channel suffix.
        switch (version.substring(0, VERSION_LENGTH)) {
            case "2022.04.25.1317":
            case "2022.11.19.1218":
            case "2023.05.29.1924":
            case "2023.09.27.1710":
            case "2024.01.19.1541":
            case "2024.08.07.2014":
            case "2024.09.03.1028":
            case "2025.02.25.1521":
            case "2025.10.15.1127":
            case "2026.06.03.0859":
            case "2026.07.31.1733":
                return CCPA;
            case "2020.01.17.1754":
            case "2020.10.27.1239":
            case "2021.02.23.1758":
            case "2021.05.06.2039":
            case "2021.08.30.1821":
            case "2021.12.22.1647":
            case "2022.04.25.1323":
            case "2022.12.08.1636":
            case "2023.06.02.1720":
            case "2023.10.11.1035":
            case "2024.09.27.1710":
            case "2025.04.17.1054":
                return CCPW;
            default:
                return UNKNOWN;
        }
    }
}
