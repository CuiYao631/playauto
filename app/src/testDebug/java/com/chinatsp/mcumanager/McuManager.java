package com.chinatsp.mcumanager;

/** 仅供 API 19 测试，方法签名与 S111 framework2.jar 一致。 */
public final class McuManager {
    public static McuManager instance;
    public Config.WidthLightStatus reading;
    public McuDataChangedListener listener;
    public boolean failRead;
    public int registrations;

    public static McuManager getInstance() {
        return instance;
    }

    public Config.WidthLightStatus getWidthLightStatus() {
        if (failRead) throw new IllegalStateException("MCU offline");
        return reading;
    }

    public void addMcuDataChangedCallback(McuDataChangedListener callback) {
        if (listener != null) throw new AssertionError("duplicate MCU callback");
        listener = callback;
        registrations++;
    }

    public void removeMcuDataChangedCallback(McuDataChangedListener callback) {
        if (listener != callback) throw new AssertionError("wrong MCU callback");
        listener = null;
    }
}
