package com.incall.proxy.can;

/** 仅供 API 19 测试，保留原厂接口拼写。 */
public final class CanManager {
    public enum OfLineOption { Option_Navi }
    public static String navigation;
    public static CanManager getInstance() { return new CanManager(); }

    public String getOfLineOption(OfLineOption option) {
        return option == OfLineOption.Option_Navi ? navigation : null;
    }
}
