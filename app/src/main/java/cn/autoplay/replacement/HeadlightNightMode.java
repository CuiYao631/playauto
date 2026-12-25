package cn.autoplay.replacement;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.Locale;
import java.util.concurrent.Executor;

/**
 * 读取车机 MCU 的大灯状态，用于「夜间模式 - 大灯联动」。
 *
 * <p>MCU 接口（{@code com.chinatsp.mcumanager.*}）只在车机上存在，项目里的
 * {@code app/src/mcuApi} 是从车机反推的 <b>compileOnly 桩</b>，类名、方法名、
 * 枚举常量名都可能是推测的。因此这里避免任何硬假设：
 *
 * <ul>
 *   <li><b>不依赖回调</b>：轮询 {@code getWidthLightStatus()} 作为主要数据源。
 *       回调的接口/类形态、方法名、参数类型只要有一处与推断不符，注册不会报错，
 *       却永远收不到通知 —— 只靠回调会「看起来绑定成功，实际拿不到状态」。</li>
 *   <li><b>方法名多个候选</b>：逐个尝试 {@code getWidthLightStatus} 等名字。</li>
 *   <li><b>枚举名按词元匹配</b>：{@code LIGHT_OPEN}、{@code WIDTH_LIGHT_ON}、
 *       {@code OPEN} 都能识别；{@code INVALID}/{@code UNKNOWN} 保持原状态。</li>
 *   <li><b>绑定失败会重试</b>：车机开机时 MCU 服务可能未就绪，首次失败不代表永久不可用。</li>
 * </ul>
 */
final class HeadlightNightMode {
    static final String PREF_MODE = "night_mode";
    static final int FOLLOW_PHONE = 2;
    static final int FOLLOW_HEADLIGHTS = 3;

    static boolean isEnabled(SharedPreferences prefs) {
        // 仅未设置时使用版本默认值。旧版手动昼夜值 0/1 仍按跟随手机处理。
        return prefs.getInt(PREF_MODE, EditionPreferences.DEFAULT_NIGHT_MODE) == FOLLOW_HEADLIGHTS;
    }

    interface Diagnostics {
        void record(String message);
    }

    private static final String TAG = "AutoPlayHeadlights";

    /** 轮询间隔。MCU 状态读取是一次本地调用，2 秒一次开销可忽略。 */
    private static final long POLL_INTERVAL_MS = 2000L;
    /** 绑定失败或连续读不到有效灯光时的重绑间隔。 */
    private static final long REBIND_INTERVAL_MS = 15_000L;
    private static final String MCU_MANAGER = "com.chinatsp.mcumanager.McuManager";

    private static final String[] GET_STATUS_NAMES = {
            "getWidthLightStatus", "getLightStatus", "getWideLightStatus",
            "getPositionLightStatus", "getIlluminanceStatus",
    };
    private static final String[] ADD_CALLBACK_NAMES = {
            "addMcuDataChangedCallback", "registerMcuDataChangedCallback",
            "addDataChangedCallback", "registerDataChangedCallback",
            "addListener", "registerListener",
    };
    private static final String[] REMOVE_CALLBACK_NAMES = {
            "removeMcuDataChangedCallback", "unregisterMcuDataChangedCallback",
            "removeDataChangedCallback", "unregisterDataChangedCallback",
            "removeListener", "unregisterListener",
    };

    private final Context context;
    private final Handler handler;
    private final Runnable changed;
    private final Diagnostics diagnostics;
    private Object manager;
    private Object listener;
    private Method removeCallback;
    private Method getStatus;
    private boolean attempted;
    private int generation;
    private int nightSetting = -1;
    private long unavailableSince = -1;
    private boolean rebindReported;
    /** 本次 MCU 读数与已应用的昼夜模式分开，原车启动值不能证明 MCU 正常。 */
    private String lastRawStatus = "未读取";
    /** 当前绑定或采集失败的原因。 */
    private String bindError = "";
    private final Runnable pollTask = this::tick;

    HeadlightNightMode(Context context, Handler handler, Runnable changed, Diagnostics diagnostics) {
        this.context = context;
        this.handler = handler;
        this.changed = changed;
        this.diagnostics = diagnostics;
    }

    int currentSetting() {
        return nightSetting;
    }

    /** 最近一次 MCU 读数。 */
    String lastRawStatus() {
        return lastRawStatus;
    }

    /** 当前绑定或采集失败的原因。 */
    String bindError() {
        return bindError;
    }

    /** 真实 MCU 是否已接上。 */
    boolean mcuAvailable() {
        return manager != null && unavailableSince < 0 && nightSetting >= 0;
    }

    /**
     * 反射判断车机 MCU 管理接口是否存在，不看是否已绑定。
     *
     * <p>供环境检测页使用：绑定状态需要走完整绑定流程，而「本机到底有没有这个
     * 接口」是一个纯类存在性问题，普通手机上就能立刻得到结论。
     */
    static boolean managerClassPresent() {
        try {
            Class.forName(MCU_MANAGER);
            return true;
        } catch (ClassNotFoundException | RuntimeException | LinkageError exception) {
            return false;
        }
    }

    /**
     * 把 MCU 状态对象解释成夜间模式取值。
     *
     * <p>只在真正认出「开」或「关」时才改变状态；无法识别（{@code null}、
     * {@code INVALID}/{@code UNKNOWN}、非枚举/整数/字符串）一律保留原值，
     * 避免一次异常值把已有的夜间模式翻掉。
     *
     * @param previous 当前已知取值，{@code -1} 表示尚未确定
     */
    static int settingForStatus(Object status, int previous) {
        if (status == null) {
            return previous;
        }
        if (status instanceof Number) {
            // 通用 getter 仅认 0/1。S111 的原始整数编码已由原车框架转换为枚举。
            int value = ((Number) status).intValue();
            return value == 0 || value == 1 ? value : previous;
        }
        if (status instanceof Boolean) {
            return ((Boolean) status) ? 1 : 0;
        }
        String name = status instanceof Enum<?> ? ((Enum<?>) status).name() : status.toString();
        if (name == null || name.isEmpty()) {
            return previous;
        }
        Boolean parsed = parseLightName(name);
        return parsed == null ? previous : (parsed ? 1 : 0);
    }

    /**
     * 按词元解析状态名，避免依赖具体常量拼写。
     *
     * @return {@code TRUE} 开、{@code FALSE} 关、{@code null} 无法识别
     */
    private static Boolean parseLightName(String raw) {
        String[] tokens = raw.toUpperCase(Locale.ROOT).split("[^A-Z0-9]+");
        boolean open = false;
        boolean close = false;
        for (String token : tokens) {
            switch (token) {
                case "INVALID":
                case "UNKNOWN":
                case "NONE":
                case "NULL":
                case "ERROR":
                case "FAIL":
                    return null;
                case "OPEN":
                case "ON":
                case "ENABLE":
                case "ENABLED":
                case "HIGH":
                case "TRUE":
                case "NIGHT":
                case "DARK":
                    open = true;
                    break;
                case "CLOSE":
                case "CLOSED":
                case "OFF":
                case "DISABLE":
                case "DISABLED":
                case "LOW":
                case "FALSE":
                case "DAY":
                case "BRIGHT":
                    close = true;
                    break;
                default:
                    break;
            }
        }
        if (open && !close) {
            return Boolean.TRUE;
        }
        if (close && !open) {
            return Boolean.FALSE;
        }
        return null;
    }

    // 原厂 TSetServices 的 NaviService.setCarMode 在两套导航上使用相反的编码。
    static int settingForCarMode(String option, int mode) {
        if (mode != 0 && mode != 1) return -1;
        if ("GaoDe".equals(option)) return 1 - mode;
        if ("Tencent".equals(option)) return mode;
        return -1;
    }

    /** 只在启用时读取一次。原车 CAN 查询放在后台，迟到结果不能覆盖 MCU。 */
    private void readStartupMode(int epoch) {
        try {
            Class<?> can = Class.forName("com.incall.proxy.can.CanManager");
            Class<?> optionType = Class.forName("com.incall.proxy.can.CanManager$OfLineOption");
            Object instance = can.getMethod("getInstance").invoke(null);
            String option = (String) can.getMethod("getOfLineOption", optionType)
                    .invoke(instance, optionType.getField("Option_Navi").get(null));
            int mode = Settings.System.getInt(context.getContentResolver(), "car_mode", -1);
            int setting = settingForCarMode(option, mode);
            handler.post(() -> {
                if (!attempted || epoch != generation || nightSetting >= 0) return;
                if (setting < 0) {
                    diagnostics.record("大灯联动：原厂导航配置或 car_mode 无效，等待 MCU");
                    return;
                }
                nightSetting = setting;
                diagnostics.record("大灯联动：启动时采用原车 " + option + " car_mode=" + mode
                        + "（" + modeName(setting) + "），等待 MCU");
                changed.run();
            });
        } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
            handler.post(() -> {
                if (attempted && epoch == generation && nightSetting < 0) {
                    diagnostics.record("大灯联动：原车 car_mode 读取失败，"
                            + exception.getClass().getSimpleName());
                }
            });
        }
    }

    void start(Executor worker) {
        if (attempted) return;
        attempted = true;
        int epoch = ++generation;
        worker.execute(() -> readStartupMode(epoch));
        bind(epoch);
        schedulePoll();
    }

    void stop() {
        if (!attempted) return;
        generation++;
        attempted = false;
        unavailableSince = -1;
        rebindReported = false;
        lastRawStatus = "未读取";
        bindError = "";
        handler.removeCallbacks(pollTask);
        releaseListener();
        nightSetting = -1;
        diagnostics.record("大灯联动已关闭");
    }

    private void schedulePoll() {
        if (!attempted) return;
        handler.removeCallbacks(pollTask);
        handler.postDelayed(pollTask, POLL_INTERVAL_MS);
    }

    private void tick() {
        if (!attempted) return;
        if (manager != null) readStatus(generation);
        if (unavailableSince >= 0
                && SystemClock.elapsedRealtime() - unavailableSince >= REBIND_INTERVAL_MS) {
            if (!rebindReported) {
                diagnostics.record("大灯联动：持续未取得有效灯光，开始重新绑定 MCU");
                rebindReported = true;
            }
            // 先让旧回调失效，再注销监听。保留已应用模式，直到新的有效读数到达。
            generation++;
            releaseListener();
            unavailableSince = SystemClock.elapsedRealtime();
            bind(generation);
        }
        schedulePoll();
    }

    private void readStatus(int epoch) {
        if (getStatus == null) {
            unavailable("未找到 MCU 灯光读取方法");
            return;
        }
        Object status;
        try {
            status = getStatus.invoke(manager);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
            Throwable cause = exception.getCause() == null ? exception : exception.getCause();
            unavailable("读取失败 " + cause.getClass().getSimpleName());
            return;
        }
        accept(status, epoch);
    }

    private void unavailable(String reason) {
        lastRawStatus = "未读取";
        bindError = reason;
        if (unavailableSince >= 0) return;
        unavailableSince = SystemClock.elapsedRealtime();
        diagnostics.record("大灯联动：MCU 暂不可用，" + reason);
    }

    private static String modeName(int setting) {
        return setting == 1 ? "夜间" : "白天";
    }

    private void accept(Object status, int epoch) {
        if (epoch != generation || !attempted || manager == null) return;
        int next = settingForStatus(status, -1);
        if (next < 0) {
            unavailable(status == null ? "未读取到灯光状态" : "无效灯光值 " + describe(status));
            return;
        }
        boolean recovered = unavailableSince >= 0;
        unavailableSince = -1;
        rebindReported = false;
        bindError = "";
        lastRawStatus = describe(status);
        boolean modeChanged = next != nightSetting;
        nightSetting = next;
        if (recovered || modeChanged) {
            diagnostics.record("大灯联动：" + (recovered ? "MCU 已恢复，" : "MCU ")
                    + (next == 1 ? "开灯" : "关灯") + "（" + modeName(next)
                    + "），原始值=" + lastRawStatus);
        }
        if (modeChanged) changed.run();
    }

    // ---- 绑定 ----

    private void bind(int epoch) {
        if (epoch != generation) {
            return;
        }
        try {
            Class<?> managerType = Class.forName(MCU_MANAGER);
            Object instance = obtainManager(managerType);
            if (instance == null) {
                throw new IllegalStateException("McuManager.getInstance() 返回 null");
            }
            manager = instance;
            getStatus = findMethod(managerType, GET_STATUS_NAMES, 0);
            registerCallback(managerType, epoch);
            Log.i(TAG, "MCU 已绑定：manager=" + managerType.getName()
                    + "，状态方法=" + (getStatus == null ? "未找到" : getStatus.getName())
                    + "，回调=" + (listener == null ? "未注册" : "已注册"));
            readStatus(epoch);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
            releaseListener();
            unavailable("绑定失败 " + exception.getClass().getSimpleName() + " " + exception.getMessage());
        }
    }

    private Object obtainManager(Class<?> managerType) throws ReflectiveOperationException {
        Method noArg = findMethod(managerType, new String[]{"getInstance"}, 0);
        if (noArg != null) {
            return noArg.invoke(null);
        }
        Method withContext = findMethod(managerType, new String[]{"getInstance"}, 1);
        if (withContext != null && context != null) {
            return withContext.invoke(null, context);
        }
        Method getter = findMethod(managerType, new String[]{"getMcuManager"}, 0);
        return getter == null ? null : getter.invoke(null);
    }

    /**
     * 注册状态回调。回调只是「更及时」的优化，失败不影响轮询。
     *
     * <p>监听类型是接口时用 {@link Proxy} 动态代理（不关心方法名，只看参数个数与
     * 名字里是否含 light），是类时才用 {@link Callback} 子类。
     */
    private void registerCallback(Class<?> managerType, int epoch) {
        Method add = findMethod(managerType, ADD_CALLBACK_NAMES, 1);
        if (add == null) {
            Log.i(TAG, "MCU 没有可用的注册回调方法，只使用轮询");
            return;
        }
        Class<?> listenerType = add.getParameterTypes()[0];
        try {
            listener = listenerType.isInterface()
                    ? createProxy(listenerType, epoch)
                    : new Callback(this, epoch);
            add.invoke(manager, listener);
            removeCallback = findMethod(managerType, REMOVE_CALLBACK_NAMES, 1);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
            Log.w(TAG, "注册大灯回调失败，改用轮询：" + exception);
            listener = null;
            removeCallback = null;
        }
    }

    private Object createProxy(Class<?> listenerType, int epoch) {
        InvocationHandler invocation = (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                if ("hashCode".equals(method.getName())) return System.identityHashCode(proxy);
                if ("equals".equals(method.getName())) return proxy == args[0];
                if ("toString".equals(method.getName())) return TAG;
            }
            if (args != null && args.length == 1
                    && method.getName().toLowerCase(Locale.ROOT).contains("light")) {
                Object status = args[0];
                if (handler != null) {
                    handler.post(() -> accept(status, epoch));
                } else {
                    accept(status, epoch);
                }
            }
            return null;
        };
        return Proxy.newProxyInstance(listenerType.getClassLoader(),
                new Class<?>[]{listenerType}, invocation);
    }

    private void releaseListener() {
        if (manager != null && listener != null && removeCallback != null) {
            try {
                removeCallback.invoke(manager, listener);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
                Log.w(TAG, "移除大灯监听失败", exception);
            }
        }
        listener = null;
        removeCallback = null;
        getStatus = null;
        manager = null;
    }

    private static Method findMethod(Class<?> type, String[] names, int paramCount) {
        Method[] methods = safeMethods(type);
        for (String name : names) {
            for (Method method : methods) {
                if (!method.getName().equals(name)) {
                    continue;
                }
                if (method.getParameterTypes().length == paramCount
                        && Modifier.isPublic(method.getModifiers())) {
                    return method;
                }
            }
        }
        return null;
    }

    private static String describe(Object status) {
        return status instanceof Enum<?> ? ((Enum<?>) status).name() : String.valueOf(status);
    }

    private static Method[] safeMethods(Class<?> type) {
        try {
            return type.getMethods();
        } catch (RuntimeException | LinkageError exception) {
            return new Method[0];
        }
    }

    /**
     * 大灯回调监听器（仅当监听类型是<b>类</b>时使用）。
     *
     * <p>监听类型是接口时走 {@link Proxy}，不会加载本类 —— 因此这里可以安全继承
     * 桩代码里的类，即使真机上的同名类型是接口也不会触发链接错误。
     */
    private static final class Callback extends com.chinatsp.mcumanager.McuDataChangedListener {
        private final HeadlightNightMode owner;
        private final int epoch;

        Callback(HeadlightNightMode owner, int epoch) {
            this.owner = owner;
            this.epoch = epoch;
        }

        @Override
        public void onWidthLightStatusChanged(
                com.chinatsp.mcumanager.Config.WidthLightStatus status) {
            if (owner.handler != null) {
                owner.handler.post(() -> owner.accept(status, epoch));
            } else {
                owner.accept(status, epoch);
            }
        }
    }
}
