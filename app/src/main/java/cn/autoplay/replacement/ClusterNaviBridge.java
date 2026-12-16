package cn.autoplay.replacement;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 把盒子下发的 {@code CMD 42 / 200} 导航数据自动转成仪表广播（规范 §4.1）。
 *
 * <p>{@link ClusterNavi} 只负责"按规范拼报文"，本类负责把盒子的事件流翻译成
 * ①②③④：何时开始、转向图标怎么映射、什么情况下值得发、什么情况下必须收尾。
 *
 * <p><b>四条硬约束</b>：
 *
 * <ul>
 *   <li><b>每次都先补 ①</b>：车机仪表可能刚上电/刚重启，错过最初那次 ① 就永远不显示。
 *       ① 是幂等的状态设置，重复发无副作用。</li>
 *   <li><b>节流</b>：盒子每约 0.5 s 一条增量包，逐包转发会在车总线上刷屏。
 *       常规更新限频，受限时由调用方按 {@link #retryAt()} 补发最新状态。
 *       首次完整转向、环岛和目的地等关键图标切换不受此限制。</li>
 *   <li><b>②③ 成对</b>：规范 §4.1 明确只发 ② 仪表不会更新，所以
 *       {@link #onNavigationUpdate} 永远同时产出 ② 和 ③。</li>
 *   <li><b>④ 必须先发 {@code NAVIGATION_STOPPED}</b>：只发结束状态不会清图标。</li>
 * </ul>
 *
 * <p>盒子断开（拔线、USB 抖动、会话异常结束）时必须调用 {@link #onNavigationEnded()}，
 * 否则仪表会永远停在最后一个图标上。
 *
 * <p>本类不依赖 Android API，便于在 {@code ProtocolFrameSelfTest} 里直接跑。
 */
final class ClusterNaviBridge {
    /** 常规下发的最短间隔。 */
    static final long MIN_INTERVAL_MS = 1000L;
    private static final int ARRIVAL_ICON_MAX_METERS = 100;

    private final ClusterNavi navi;

    /** 上次下发的内容，用于"没变化就不发"。 */
    private int lastIconId = -1;
    private int lastDistance = -1;
    private int lastRemainMeters = -1;
    private int lastRemainSeconds = -1;
    private String lastRoad = "";
    private long lastSentAt;
    private long retryAt;
    private int lastGuidanceIconId = -1;
    private int lastGuidanceDistance = -1;

    ClusterNaviBridge(ClusterNavi navi) {
        this.navi = navi;
    }

    boolean isActive() {
        return navi.isActive();
    }

    /** 最近一次更新因限频被推迟的发送时间，与 now 同一时钟。0 表示无需补发。 */
    long retryAt() {
        return retryAt;
    }

    /** 跟随刚下发的 ②，沿用已修正的方向、环岛保持和终点预告距离。 */
    void sendFullUpdate(FullClusterNavigation output, NavigationText text, long delayMs) {
        output.update(lastIconId, lastDistance, text.destinationDistance(), text.destinationSeconds(),
                text.destinationReached(), false, delayMs);
    }

    /** 丢弃全部状态（会话断开/重连）。不会产生结束广播。 */
    void reset() {
        navi.reset();
        clearLastUpdate();
    }

    /**
     * 一包导航增量数据 → 需要下发的广播。
     *
     * <p><b>每次都先补 ①</b>：车机仪表可能刚上电、刚重启，或在上一轮会话里掉线，
     * 错过最初那一次 ① 之后即使 ②③ 一直发也不会显示。多发的 ① 是幂等的状态设置，
     * 原车收到 {@code EXTRA_STATE=8} 只是"置为导航中"。
     *
     * @param now 当前时间（毫秒），测试可注入
     * @return 待发送的消息；无需发送时为空列表
     */
    List<ClusterNavi.Message> onNavigationUpdate(NavigationText text, BoxModel boxModel, long now) {
        retryAt = 0L;
        if (text == null || !text.shouldShow(now)) {
            return Collections.emptyList();
        }
        int iconId = resolvedIconId(text, boxModel);
        // 转向距离未下发时不能编一个出来：盒子是增量包，某些包只带剩余里程/时间。
        // 没有已知的转向距离就只发 ①③，等真实值到了再补 ②③。
        int approachDistance = text.approachingDestinationDistance();
        int turnDistance = approachDistance > 0 ? approachDistance : text.turnDistance();
        boolean destinationReached = text.destinationReached();
        boolean retainGuidance = iconId == ClusterNaviIcons.ID_CLEAR
                && text.isArrivalInstruction() && !text.endPending();
        if (retainGuidance) {
            // 终点还远时保留上一条实际下发的指引。
            iconId = lastGuidanceIconId >= 0 ? lastGuidanceIconId : ClusterNaviIcons.ID_KEEP_STRAIGHT;
            if (lastGuidanceDistance >= 0) turnDistance = lastGuidanceDistance;
        }
        if (destinationReached || text.isReplanning()) {
            turnDistance = 0;
            lastGuidanceIconId = lastGuidanceDistance = -1;
        } else if (!retainGuidance && (text.isRoundaboutExitInstruction()
                || iconId == ClusterNaviIcons.ID_ROUNDABOUT_EXIT)) {
            turnDistance = text.roundaboutExitDistance();
        }
        if (turnDistance < 0) {
            turnDistance = lastDistance;
        }
        int distance = turnDistance < 0 ? -1 : clampDistance(turnDistance);
        int remainMeters = destinationReached ? 0 : Math.max(0, text.destinationDistance());
        int remainSeconds = destinationReached ? 0 : Math.max(0, text.destinationSeconds());
        String road = text.roadName();

        // !navi.isActive() 也要算"有变化"：别处（设置页 ④、Activity 销毁）可能已把
        // 状态机 stop 掉，此时下一包必须重新发 ① 才能重新接上仪表。
        boolean changed = !navi.isActive()
                || iconId != lastIconId
                || distance != lastDistance
                || remainMeters != lastRemainMeters
                || remainSeconds != lastRemainSeconds
                || !road.equals(lastRoad);
        boolean urgentIconChange = distance >= 0
                && (iconId == ClusterNaviIcons.ID_ARRIVE
                        || iconId == ClusterNaviIcons.ID_CLEAR
                        || iconId == ClusterNaviIcons.ID_UTURN_LEFT
                        || iconId == ClusterNaviIcons.ID_ROUNDABOUT_ENTRY
                        || iconId == ClusterNaviIcons.ID_ROUNDABOUT_EXIT
                        || lastIconId == ClusterNaviIcons.ID_ARRIVE
                        || text.isRoundaboutExitInstruction()
                        || lastIconId == ClusterNaviIcons.ID_ROUNDABOUT_EXIT)
                && (lastIconId != iconId || lastDistance < 0);
        if (!changed) return Collections.emptyList();
        // 先到的路线摘要可能已经占用了本秒的发送机会，不能因此漏掉第一组图标和距离。
        boolean firstTurn = iconId >= 0 && distance >= 0 && (lastIconId < 0 || lastDistance < 0);
        if (navi.isActive() && !firstTurn && !destinationReached && !urgentIconChange
                && now - lastSentAt < MIN_INTERVAL_MS) {
            retryAt = lastSentAt + MIN_INTERVAL_MS;
            return Collections.emptyList();
        }

        List<ClusterNavi.Message> messages = new ArrayList<>(3);
        // ① 每次重发：仪表可能没接上过
        messages.addAll(navi.start(true));
        if (distance >= 0 && iconId >= 0) {
            messages.addAll(navi.turn(iconId, distance));
            if (!retainGuidance && iconId != ClusterNaviIcons.ID_CLEAR && iconId != ClusterNaviIcons.ID_ARRIVE) {
                lastGuidanceIconId = iconId;
                lastGuidanceDistance = distance;
            }
        }
        messages.addAll(navi.flush(remainMeters, remainSeconds,
                remainText(remainSeconds), 0, road, ""));

        lastIconId = iconId;
        if (distance >= 0) {
            lastDistance = distance;
        }
        lastRemainMeters = remainMeters;
        lastRemainSeconds = remainSeconds;
        lastRoad = road;
        lastSentAt = now;
        return messages;
    }

    /**
     * 导航结束 → ④。
     *
     * <p>盒子可能不发 507，{@code NaviStatus=0} 也可能被 {@link NavigationText}
     * 的防抖吞掉，所以调用方应在"确认真的结束"时调用；未开始时返回空列表。
     */
    List<ClusterNavi.Message> onNavigationEnded() {
        clearLastUpdate();
        return navi.stop();
    }

    private void clearLastUpdate() {
        lastIconId = -1;
        lastDistance = -1;
        lastRemainMeters = -1;
        lastRemainSeconds = -1;
        lastRoad = "";
        lastSentAt = 0L;
        retryAt = 0L;
        lastGuidanceIconId = lastGuidanceDistance = -1;
    }

    /**
     * 解析仪表应显示的图标。
     *
     * <p><b>三级降级，`NaviTurnSide` 不参与主判断</b>：
     * <ol>
     *   <li>{@code NaviOrderTypeNew}（高德转向图标编号）——主索引，能区分环岛第几出口；</li>
     *   <li>该字段缺失、或取值本身不带方向（{@code 52~72} 复杂路口 / {@code 999} / 表外）
     *       时，用 {@code NaviManeuverType}；</li>
     *   <li>两者都无效时才退化到 {@link Maneuver}（转向角 → 左右侧）。</li>
     * </ol>
     *
     * <p>早期实现只认 {@code NaviOrderTypeNew}，字段缺失时返回固定常量
     * {@code ID_STRAIGHT}，于是仪表**永远显示直行**——即使左右转数据在包里。
     * 这就是"图标一直显示直行"的根因。
     */
    static int iconIdFor(NavigationText text, BoxModel boxModel) {
        int iconId = text == null ? -1 : resolvedIconId(text, boxModel);
        return iconId < 0 ? ClusterNaviIcons.ID_STRAIGHT : iconId;
    }

    private static int resolvedIconId(NavigationText text, BoxModel boxModel) {
        if (text.destinationReached() && text.hasContent()) return ClusterNaviIcons.ID_ARRIVE;
        if (text.isReplanning()) return ClusterNaviIcons.ID_CLEAR;
        if (!text.endPending() && text.isHoldingRoundaboutExit()) {
            return ClusterNaviIcons.ID_ROUNDABOUT_EXIT;
        }
        if (text.isArrivalInstruction()) {
            int distance = text.approachingDestinationDistance();
            return distance > 0 && distance <= ARRIVAL_ICON_MAX_METERS
                    ? ClusterNaviIcons.ID_ARRIVE : ClusterNaviIcons.ID_CLEAR;
        }
        if (text.isRoundaboutExitInstruction()) {
            int exit = text.roundaboutExitNumber();
            return exit > 0 && text.roundaboutExitDistance() > 0
                    ? ClusterNaviIcons.ID_ROUNDABOUT_EXIT_1 + (exit - 1) * 4
                    : ClusterNaviIcons.ID_ROUNDABOUT_EXIT;
        }
        if (text.shouldDeferRoundaboutEntry()) return ClusterNaviIcons.ID_KEEP_STRAIGHT;
        if (text.isRoundaboutEntryInstruction()) return ClusterNaviIcons.ID_ROUNDABOUT_ENTRY;
        if (text.isUTurnInstruction()) {
            return text.isWithinUTurnPreview() ? ClusterNaviIcons.ID_UTURN_LEFT : ClusterNaviIcons.ID_KEEP_STRAIGHT;
        }
        if (text.isLeftForwardInstruction()) return ClusterNaviIcons.ID_KEEP_LEFT;
        int iconId = iconIdFor(text.orderTypeNew(), text.maneuverType());
        if (iconId < 0) {
            Maneuver maneuver = text.resolvedManeuver();
            if (maneuver == Maneuver.UNKNOWN) return -1;
            iconId = iconIdForManeuver(maneuver);
        }
        if (iconId == ClusterNaviIcons.ID_ARRIVE) return ClusterNaviIcons.ID_CLEAR;
        // 已识别的 CCPA 和 CCPW 都按仪表图标表发送基础左右转。
        if (boxModel == BoxModel.CCPA || boxModel == BoxModel.CCPW) {
            if (iconId == ClusterNaviIcons.ID_LEFT) return ClusterNaviIcons.ID_RIGHT;
            if (iconId == ClusterNaviIcons.ID_RIGHT) return ClusterNaviIcons.ID_LEFT;
        }
        return iconId;
    }

    /**
     * 纯字段版降级：只用盒子直接下发的两个转向编号判断图标。
     *
     * @return 命中的仪表 ID；{@code -1} 表示两个编号都没给出方向，
     *         调用方应继续降级到转向角/左右侧
     */
    static int iconIdFor(int orderTypeNew, int maneuverType) {
        if (orderTypeNew > 0) {
            // 匝道编号本身不区分左右，盒子另用机动类型给出靠左或靠右。
            Maneuver rampDirection = Maneuver.directionalRamp(orderTypeNew, maneuverType);
            if (rampDirection != Maneuver.UNKNOWN) return iconIdForManeuver(rampDirection);
            int byOrderType = iconIdForOrderType(orderTypeNew);
            if (byOrderType == ClusterNaviIcons.ID_STRAIGHT && maneuverType == 5) {
                return ClusterNaviIcons.ID_KEEP_STRAIGHT;
            }
            if (byOrderType >= 0) return byOrderType;
        }
        if (maneuverType > 0) {
            return iconIdForManeuverType(maneuverType);
        }
        return -1;
    }

    /**
     * {@code NaviManeuverType} → 仪表 GAODE ID。
     *
     * <p>该字段语义<b>未实抓确认</b>，见 {@link Maneuver#fromManeuverType(int)}：
     * 只采用方向明确的取值，其余返回 {@code -1} 让调用方继续降级。
     */
    static int iconIdForManeuverType(int maneuverType) {
        if (maneuverType == 5) return ClusterNaviIcons.ID_KEEP_STRAIGHT; // FollowRoad
        Maneuver maneuver = Maneuver.fromManeuverType(maneuverType);
        if (maneuver == null || maneuver == Maneuver.UNKNOWN) return -1;
        return iconIdForManeuver(maneuver);
    }

    /** {@link Maneuver} → 仪表 GAODE ID。仪表没有"稍向左/右"，并入靠左/靠右。 */
    static int iconIdForManeuver(Maneuver maneuver) {
        if (maneuver == null) return ClusterNaviIcons.ID_STRAIGHT;
        switch (maneuver) {
            case LEFT:
            case SHARP_LEFT:
                return ClusterNaviIcons.ID_RIGHT;
            case RIGHT:
            case SHARP_RIGHT:
                return ClusterNaviIcons.ID_LEFT;
            case SLIGHT_LEFT:
            case KEEP_LEFT:
                return ClusterNaviIcons.ID_KEEP_LEFT;
            case SLIGHT_RIGHT:
            case KEEP_RIGHT:
            case RAMP:
                return ClusterNaviIcons.ID_KEEP_RIGHT;
            case UTURN:
                return ClusterNaviIcons.ID_UTURN_LEFT;
            case ARRIVE:
                return ClusterNaviIcons.ID_ARRIVE;
            // 不知道第几出口时只能画第 1 出口，好过画直行
            case ROUNDABOUT:
                return ClusterNaviIcons.ID_ROUNDABOUT_EXIT_1;
            case STRAIGHT:
            case START:
            case UNKNOWN:
            default:
                return ClusterNaviIcons.ID_STRAIGHT;
        }
    }

    /**
     * 高德转向图标编号（{@code NaviOrderTypeNew}）→ 仪表 GAODE ID。
     *
     * <p>两套编号不是同一个空间：盒子给的是手机导航的转向类型（1~72），
     * 仪表要的是原车映射表里的 {@code GAODE ID}（见 {@link ClusterNaviIcons}）。
     * 这里保留旧版对照表；已识别盒子的左右转在最终选择图标时处理。
     *
     * @return 表内可显示的 ID；{@code -1} 表示该编号本身不带方向
     *         （{@code 52~72} 复杂路口、{@code 999}、表外取值），调用方应降级到
     *         {@code NaviManeuverType}
     */
    static int iconIdForOrderType(int orderTypeNew) {
        // 环岛各出口 11~18 → 第 1~8 出口（235 起每档 +4）
        if (orderTypeNew >= 11 && orderTypeNew <= 18) {
            return ClusterNaviIcons.ID_ROUNDABOUT_EXIT_1 + (orderTypeNew - 11) * 4;
        }
        // 左转分级 / 右转分级沿用基础箭头：仪表没有细分图形
        if (orderTypeNew >= 31 && orderTypeNew <= 39) return ClusterNaviIcons.ID_RIGHT;
        if (orderTypeNew >= 40 && orderTypeNew <= 51) return ClusterNaviIcons.ID_LEFT;
        // 匝道 / 出口：靠右驶出比"环岛出口"更贴近实际
        if (orderTypeNew >= 20 && orderTypeNew <= 22) return ClusterNaviIcons.ID_KEEP_RIGHT;
        switch (orderTypeNew) {
            case 1:
            case 8:  return ClusterNaviIcons.ID_STRAIGHT;
            case 2:  return ClusterNaviIcons.ID_RIGHT;
            case 3:  return ClusterNaviIcons.ID_LEFT;
            case 4:  return ClusterNaviIcons.ID_KEEP_LEFT;
            case 5:  return ClusterNaviIcons.ID_KEEP_RIGHT;
            case 6:  return ClusterNaviIcons.ID_REAR_LEFT;
            case 7:  return ClusterNaviIcons.ID_REAR_RIGHT;
            case 9:  return ClusterNaviIcons.ID_KEEP_LEFT;
            case 10: return ClusterNaviIcons.ID_KEEP_RIGHT;
            // 左舵车按左掉头显示；右掉头（ID 24）留给右舵车型
            case 19: return ClusterNaviIcons.ID_UTURN_LEFT;
            default: break;
        }
        // 52~72 复杂路口不带方向（见 Maneuver 类注释）、999 未命中、表外取值：
        // 返回 -1 让调用方降级到 NaviManeuverType / Maneuver，而不是在这里硬画直行。
        return -1;
    }

    /** 仪表要求 {@code 1..65534} 米。 */
    static int clampDistance(int meters) {
        if (meters < ClusterNavi.MIN_DISTANCE) return ClusterNavi.MIN_DISTANCE;
        if (meters > ClusterNavi.MAX_DISTANCE) return ClusterNavi.MAX_DISTANCE;
        return meters;
    }

    /** {@code ROUTE_REMAIN_TIME_STRING}：原车只做展示，给个短文本即可。 */
    static String remainText(int seconds) {
        if (seconds <= 0) return "";
        if (seconds < 60) return "1 min";
        return (seconds / 60) + " min";
    }
}
