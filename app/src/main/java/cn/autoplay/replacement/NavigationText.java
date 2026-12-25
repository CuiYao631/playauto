package cn.autoplay.replacement;

import org.json.JSONObject;

/**
 * 导航文字状态（{@code CMD_DASHBOARD_DATA 42} 子类型 {@code 200} 的增量 JSON）。
 *
 * <p>盒子每次只下发<b>发生变化的字段</b>，例如每约 0.5 s 来一条
 * {@code {"NaviRemainDistance":53}}，路名变化时才发 {@code NaviRoadName}。
 * 因此这里必须做<b>字段级合并</b>：{@code -1}（整数）或空串（字符串）表示
 * 「本次未更新」，要保留旧值。
 *
 * <p>{@code NaviStatus} 语义：{@code >0} 导航中（实测 {@code 2}）、{@code 0}
 * 导航结束、{@code -1} 本次未更新。实测导航刚建立时盒子会在 {@code 2} 与
 * {@code 0} 之间快速跳变，直接按 0 清空会让副屏闪烁，所以清空要防抖：
 * {@link #shouldShow(long)} 只在超过 {@link #CLEAR_DEBOUNCE_MS} 没有有效数据时
 * 才返回 {@code false}。
 *
 * <p>本类不依赖任何 Android API，便于在 {@code ProtocolFrameSelfTest} 里直接跑。
 */
final class NavigationText {
    /** 收到 {@code NaviStatus=0} 后，多久没有新的有效数据才真正清空。 */
    static final long CLEAR_DEBOUNCE_MS = 3000L;
    /** 同一步的距离和动作可能分包发送，CCPW 实测相隔 17~66 ms。 */
    static final long STEP_MERGE_MS = 100L;
    private static final int ROUNDABOUT_ENTRY_PREVIEW_METERS = 50;
    private static final int TURN_PREVIEW_METERS = 500;
    private static final int DESTINATION_PREVIEW_METERS = 300;
    private static final int ARRIVAL_FLAG_METERS = 30;
    private static final int PREVIEW_HYSTERESIS_METERS = 5;
    private static final int ROUNDABOUT_EXIT_HOLD_METERS = 10;

    private String road = "";
    private String destination = "";
    private int turnDistance = -1;
    private int destinationDistance = -1;
    private int destinationSeconds = -1;
    private int arrivalStepDistance = -1;
    private long pendingDistanceAt = -1;
    private long lastActionAt = -1;
    private boolean turnPreview;
    private boolean destinationPreview;
    private boolean arrivalFlag;
    private int turnAngle = -1;
    private int turnSide = -1;
    private int maneuverType = -1;
    private int orderType = -1;
    private int orderTypeNew = -1;
    private boolean replanning;
    private boolean roundaboutExitInstruction;
    private int roundaboutExitNumber = -1;
    private int roundaboutExitDistance = -1;
    private int roundaboutExitHoldStart = -1;
    private int naviStatus = -1;
    private String status = "等待盒子上报导航数据";

    /** 最近一次有效数据/导航开始的时间（毫秒）。 */
    private long lastActiveAt;
    /** 已收到 {@code NaviStatus=0}，等待防抖结束再清空。 */
    private boolean endPending;
    /** 已确认到达，收到新路线前忽略旧路线的尾包。 */
    private boolean arrived;

    void clear(String message) {
        arrived = false;
        clearRoute(message);
    }

    private void clearRoute(String message) {
        road = destination = "";
        destinationDistance = destinationSeconds = -1;
        clearManeuver();
        replanning = false;
        naviStatus = -1;
        endPending = false;
        lastActiveAt = 0L;
        status = message;
    }

    private void clearManeuver() {
        turnDistance = -1;
        turnAngle = turnSide = maneuverType = orderType = orderTypeNew = -1;
        roundaboutExitInstruction = false;
        roundaboutExitNumber = -1;
        roundaboutExitDistance = -1;
        roundaboutExitHoldStart = -1;
        arrivalStepDistance = -1;
        pendingDistanceAt = -1;
        lastActionAt = -1;
        turnPreview = destinationPreview = arrivalFlag = false;
    }

    /** 收到 {@code CMD_CARPLAY_CMD 8 / 506}（盒子通知导航开始）时调用。 */
    void markStarted(long now) {
        if (endPending || destinationReached()) clear("等待道路及距离信息");
        lastActiveAt = now;
    }

    /** 收到 {@code 507}（盒子通知导航结束）时调用；同样走防抖。 */
    void markEnded(long now) {
        if (arrived && (!hasContent() || endPending)) return;
        if (arrived || approachingDestinationDistance() > 0 || lastActiveAt == 0L) lastActiveAt = now;
        endPending = true;
        status = "导航已结束";
    }

    /** 当前是否还有待清空的结束标记（用于安排防抖刷新）。 */
    boolean endPending() {
        return endPending;
    }

    boolean destinationReached() {
        return arrived;
    }

    long endClearDelay(long now) {
        return Math.max(0L, lastActiveAt + CLEAR_DEBOUNCE_MS - now);
    }

    /** 清除已确认结束的路线，避免下一轮状态包复用旧的转向和距离。 */
    void expireEnd(long now) {
        if (endPending() && endClearDelay(now) == 0) {
            clearRoute("导航已结束");
        }
    }

    /** 路口距离（米）；{@code -1} 表示未下发。 */
    int turnDistance() {
        return turnDistance;
    }

    /** 同方向连续路口图标相同。必须有新动作包且距离明显上跳，单独的距离波动不算。 */
    boolean hasNextTurnSince(long sentAt, int previousDistance) {
        return lastActionAt > sentAt && previousDistance >= 0
                && turnDistance > previousDistance + PREVIEW_HYSTERESIS_METERS
                && !isArrivalInstruction() && !isReplanning() && !isHoldingRoundaboutExit();
    }

    /** 到目的地剩余里程（米）；{@code -1} 表示未下发。 */
    int destinationDistance() {
        // 最后一段的路口距离就是剩余里程。盒子的总里程可能几十秒才更新一次。
        if (arrived && hasContent()) return 0;
        if (arrivalStepDistance >= 0 && isArrivalInstruction()) return arrivalStepDistance;
        return destinationDistance;
    }

    /** 到目的地剩余时间（秒）；{@code -1} 表示未下发。 */
    int destinationSeconds() {
        return destinationSeconds;
    }

    /** 当前道路名，未下发时为空串。 */
    String roadName() {
        return road;
    }

    String destinationName() {
        return destination;
    }

    /** 高德转向图标编号；{@code -1} 表示未下发。 */
    int orderTypeNew() {
        return orderTypeNew;
    }

    boolean isRoundaboutExitInstruction() {
        return roundaboutExitInstruction;
    }

    int roundaboutExitNumber() {
        return roundaboutExitNumber;
    }

    int roundaboutExitDistance() {
        return roundaboutExitInstruction ? roundaboutExitDistance : 0;
    }

    boolean isHoldingRoundaboutExit() {
        return roundaboutExitHoldStart >= 0;
    }

    boolean isReplanning() {
        return replanning;
    }

    /** {@code NaviManeuverType}；{@code -1} 表示未下发。语义未实抓确认。 */
    int maneuverType() {
        return maneuverType;
    }

    void update(JSONObject data) {
        update(data, System.currentTimeMillis());
    }

    /**
     * 合并一包导航增量数据。
     *
     * <p>字段级容错：某个字段类型不对或超出范围时只跳过该字段，不影响同一包内
     * 其他字段（盒子偶尔会把整数发成字符串）。
     *
     * @param now 用于防抖的时间戳，测试可注入
     */
    void update(JSONObject data, long now) {
        if (data == null) return;
        expireEnd(now);
        int reportedStatus = number(data, "NaviStatus", -1);
        if (destinationReached()) {
            // 部分盒子只发起步状态或机动编号，不发 506。
            if (reportedStatus != 1 && number(data, "NaviManeuverType", -1) != 11) {
                if (reportedStatus == 0) markEnded(now);
                return;
            }
            markStarted(now);
        }

        boolean wasArrival = isArrivalInstruction();
        String nextRoad = string(data, "NaviRoadName", road);
        int reportedManeuver = number(data, "NaviManeuverType", -1);
        int reportedOrder = number(data, "NaviOrderTypeNew", -1);
        if (reportedManeuver == 0 && nextRoad.equals("重新规划路线")) {
            clearManeuver();
            replanning = true;
        } else if (reportedManeuver > 0 || reportedOrder > 0) {
            replanning = false;
        }
        boolean changed = false;
        if (!nextRoad.equals(road)) {
            road = nextRoad;
            changed = true;
        }
        String nextDestination = string(data, "NaviDestinationName", destination);
        if (!nextDestination.equals(destination)) {
            destination = nextDestination;
            changed = true;
        }
        int reportedDistance = number(data, "NaviRemainDistance", -1);
        int next = reportedDistance >= 0 ? reportedDistance : turnDistance;
        if (next != turnDistance) {
            turnDistance = next;
            changed = true;
        }
        next = number(data, "NaviDistanceToDestination", destinationDistance);
        if (next != destinationDistance) {
            destinationDistance = next;
            changed = true;
        }
        next = number(data, "NaviTimeToDestination", destinationSeconds);
        if (next != destinationSeconds) {
            destinationSeconds = next;
            changed = true;
        }
        int reportedOrderType = number(data, "NaviOrderType", -1);
        if (reportedOrderType > 0 || reportedManeuver > 0 || reportedOrder > 0) lastActionAt = now;
        if (reportedDistance >= 0) {
            pendingDistanceAt = reportedDistance > 0 && reportedManeuver < 0
                    && reportedOrderType < 0 && reportedOrder < 0 ? now : -1;
        }
        boolean actionChanged = (reportedManeuver >= 0 && maneuverType >= 0 && reportedManeuver != maneuverType)
                || (reportedOrder >= 0 && orderTypeNew >= 0 && reportedOrder != orderTypeNew)
                || (reportedOrderType >= 0 && orderType >= 0 && reportedOrderType != orderType);
        next = number(data, "NaviTurnAngle", actionChanged ? -1 : turnAngle);
        if (next != turnAngle) {
            turnAngle = next;
            changed = true;
        }
        next = number(data, "NaviTurnSide", actionChanged ? -1 : turnSide);
        if (next != turnSide) {
            turnSide = next;
            changed = true;
        }
        boolean newLegacyAction = reportedOrder < 0 && replacesPreviousOrder(reportedManeuver, reportedOrderType);
        next = reportedManeuver >= 0 ? reportedManeuver : maneuverType;
        boolean maneuverChanged = next != maneuverType;
        if (next != maneuverType) {
            maneuverType = next;
            changed = true;
        }
        // 老固件切换终点和转向时可能不带新版编号，尤其不能让旧的 15 被解读为环岛第五出口。
        boolean destinationChange = (reportedOrderType == 2 && reportedManeuver == 12 && !wasArrival)
                || (wasArrival && actionChanged && reportedManeuver != 12);
        next = reportedOrder >= 0 || newLegacyAction || destinationChange ? reportedOrder : orderTypeNew;
        if (next != orderTypeNew) {
            orderTypeNew = next;
            maneuverChanged = true;
            changed = true;
        }
        int nextOrderType = reportedOrderType >= 0 ? reportedOrderType : orderType;
        // 实车 Apple 地图驶出帧使用旧版编号 16，新版编号可能是普通转弯。
        // 仅距离更新时沿用驶出状态，切换转向后清除。
        int reportedExit = number(data, "NaviRoundaboutExit", -1);
        boolean exitReported = reportedOrderType == 16 || reportedManeuver == 7
                || ((nextOrderType == 16 || roundaboutExitInstruction) && reportedExit > 0);
        boolean nextExit = exitReported || (roundaboutExitInstruction
                && !newLegacyAction && !maneuverChanged && nextOrderType == orderType);
        updateRoundaboutExit(nextExit, reportedDistance);
        if (!nextExit) {
            roundaboutExitNumber = -1;
        } else if (reportedExit >= 1 && reportedExit <= 10) {
            roundaboutExitNumber = reportedExit;
        } else if (reportedOrder >= 11 && reportedOrder <= 18 && roundaboutExitNumber < 0) {
            roundaboutExitNumber = reportedOrder - 10;
        }
        orderType = nextOrderType;
        if (nextExit != roundaboutExitInstruction) {
            roundaboutExitInstruction = nextExit;
            changed = true;
        }

        if (!isArrivalInstruction()) {
            arrivalStepDistance = -1;
        } else if (reportedDistance >= 0) {
            arrivalStepDistance = reportedDistance;
        } else if (!wasArrival && pendingDistanceAt >= 0 && now - pendingDistanceAt <= STEP_MERGE_MS) {
            // CCPA 先发 506 米，3 ms 后才发终点动作。只接纳同一批的正距离。
            arrivalStepDistance = turnDistance;
        }
        if (isArrivalInstruction() && (arrivalStepDistance == 0
                || number(data, "NaviDistanceToDestination", -1) == 0)) {
            arrived = true;
            if (endPending) lastActiveAt = now;
            status = "已到达目的地";
            if (reportedStatus == 0) markEnded(now);
            return;
        }

        int nextStatus = reportedStatus >= 0 ? reportedStatus : naviStatus;
        if (nextStatus != naviStatus) {
            naviStatus = nextStatus;
            if (naviStatus > 0) {
                endPending = false;
                changed = true;
            } else if (naviStatus == 0) {
                markEnded(now);
            }
        }

        // 包里只要还有道路/距离/转向等实际导航字段，就说明导航仍在进行。
        //
        // 实测盒子在建链瞬间会连发 NaviStatus 0/2 交替（61 ms 内 7 条）。若最后
        // 落地的是 0，endPending 会一直为 true；而下面刻意在 endPending 时不刷新
        // lastActiveAt，于是 shouldShow() 在 3 秒后返回 false，导航区永久隐藏 ——
        // 即使 42/200 一直在流，也要等盒子再发一次 NaviStatus>0 才恢复。
        boolean content = hasNavigationContent(data);
        if (content) {
            endPending = false;
        }
        updatePreviews(actionChanged || maneuverChanged || wasArrival != isArrivalInstruction());

        if (changed || content) {
            if (endPending) {
                status = "导航已结束";
            } else {
                lastActiveAt = now;
                status = "等待道路及距离信息";
            }
        } else if (!endPending && naviStatus != 0) {
            // 内容未变（例如车辆静止、距离不变）但仍在上报数据，同样算「活跃」，
            // 否则一次误发的 NaviStatus=0 会在 3 秒后把画面清掉。
            lastActiveAt = now;
        }
    }

    /** 仅带距离或路名的包沿用旧指令。起步、直行和新的明确转向不能沿用旧编号。 */
    private boolean replacesPreviousOrder(int maneuver, int order) {
        if (maneuver == 11 || maneuver == 3 || maneuver == 5) return true;
        if (maneuver <= 0 || maneuver == maneuverType || maneuver == 12) return false;
        return maneuver == 4 || (order == 7 && maneuver == 20)
                || Maneuver.fromManeuverType(maneuver) != Maneuver.UNKNOWN;
    }

    private void updateRoundaboutExit(boolean nextExit, int reportedDistance) {
        if (nextExit && !roundaboutExitInstruction) {
            roundaboutExitDistance = turnDistance;
            roundaboutExitHoldStart = -1;
        } else if (nextExit && !isHoldingRoundaboutExit() && reportedDistance >= 0) {
            // 距离可能先于下一动作上报。保留出口距离，用上跳后的读数计算驶离距离。
            if (roundaboutExitDistance >= 0
                    && reportedDistance - roundaboutExitDistance >= ROUNDABOUT_EXIT_HOLD_METERS) {
                roundaboutExitHoldStart = reportedDistance;
            } else {
                roundaboutExitDistance = reportedDistance;
            }
        } else if (!nextExit && roundaboutExitInstruction && !isHoldingRoundaboutExit()) {
            roundaboutExitHoldStart = Math.max(0, turnDistance);
        }
        if (isHoldingRoundaboutExit() && turnDistance >= 0) {
            roundaboutExitHoldStart = Math.max(roundaboutExitHoldStart, turnDistance);
            if (!nextExit && roundaboutExitHoldStart - turnDistance >= ROUNDABOUT_EXIT_HOLD_METERS) {
                roundaboutExitHoldStart = -1;
            }
        }
    }

    /** 除 {@code NaviStatus} 之外的导航内容字段（出现任意一个即视为导航进行中）。 */
    private static final String[] CONTENT_KEYS = {
            "NaviRoadName", "NaviRemainDistance", "NaviTurnAngle", "NaviTurnSide",
            "NaviManeuverType", "NaviOrderType", "NaviOrderTypeNew", "NaviRoundaboutExit",
            "NaviNextTurnTimeSeconds", "NaviTimeToDestination",
            "NaviDistanceToDestination", "NaviDestinationName",
    };

    /** 该包是否携带实际导航内容（区别于只有 {@code NaviStatus} 的状态包）。 */
    static boolean hasNavigationContent(JSONObject data) {
        for (String key : CONTENT_KEYS) {
            if (data.has(key)) {
                return true;
            }
        }
        return false;
    }

    /** 是否有可显示的内容（不代表当前应显示，需再看 {@link #shouldShow(long)}）。 */
    boolean hasContent() {
        return turnDistance >= 0 || destinationSeconds >= 0 || destinationDistance >= 0
                || !road.isEmpty() || !destination.isEmpty();
    }

    /** 当前是否应该显示导航区（含 {@code NaviStatus=0} 的 3 秒防抖）。 */
    boolean shouldShow(long now) {
        return hasContent() && (!endPending() || endClearDelay(now) > 0);
    }

    /** 第一行：{@code "44m 进入 中贸街"}。 */
    String primaryLine() {
        StringBuilder text = new StringBuilder();
        if (turnDistance >= 0) text.append(distance(turnDistance)).append(' ');
        if (!road.isEmpty()) text.append(road);
        return text.toString().trim();
    }

    /** 第二行：{@code "22分钟 | 8.6km"}。 */
    String secondaryLine() {
        int meters = destinationDistance();
        if (destinationSeconds >= 0 && meters >= 0) {
            return duration(destinationSeconds) + " | " + distance(meters);
        }
        if (destinationSeconds >= 0) return duration(destinationSeconds);
        if (meters >= 0) return distance(meters);
        if (!destination.isEmpty()) return destination;
        return "";
    }

    /**
     * 当前转向类型，用于绘制箭头。
     *
     * <p><b>优先级</b>（{@code NaviTurnSide} 不作主条件）：
     * <ol>
     *   <li>{@code NaviOrderTypeNew}——唯一主索引，命中即返回；</li>
     *   <li>{@code NaviManeuverType}——{@code OrderTypeNew} 缺失或不带方向时降级；</li>
     *   <li>{@code NaviTurnAngle}（真实角度，需足够大才有意义）；</li>
     *   <li>最后才是 {@code NaviTurnSide}，且只能给出朴素左/右转。</li>
     * </ol>
     *
     * <p>注意 {@code NaviTurnAngle} 实测常只有 {@code 1~4}，是道路走向的微小变化，
     * <b>不能</b>当作转向分类使用。
     */
    Maneuver maneuver() {
        Maneuver resolved = resolvedManeuver();
        return resolved == Maneuver.UNKNOWN ? Maneuver.STRAIGHT : resolved;
    }

    /** 桌面与导航悬浮窗共用同一步指引，避免把驶出环岛等动作配上下一路口的距离。 */
    static final class Guidance {
        final Maneuver turn;
        final int meters;
        final String instruction;

        Guidance(Maneuver turn, int meters, String instruction) {
            this.turn = turn;
            this.meters = meters;
            this.instruction = instruction;
        }
    }

    Guidance guidance() {
        Maneuver turn = resolvedManeuver();
        int distance = turnDistance();
        String instruction = turn == Maneuver.UNKNOWN ? "" : turn.label();
        if (destinationReached()) {
            turn = Maneuver.ARRIVE;
            instruction = "已到达";
            distance = -1;
        } else if (isArrivalInstruction()) {
            distance = approachingDestinationDistance();
            if (distance > 0 && !destinationPreview) {
                turn = Maneuver.STRAIGHT;
                instruction = "保持直行";
            } else if (destinationPreview && !arrivalFlag) {
                instruction = "即将到达目的地";
            }
        } else if (isRoundaboutExitInstruction()) {
            int exit = roundaboutExitNumber();
            instruction = exit > 0 ? "第" + exit + "出口" : "驶出环岛";
            if (roundaboutExitDistance() > 0) distance = roundaboutExitDistance();
        } else if (isRoundaboutEntryInstruction() && turnPreview) {
            turn = Maneuver.ROUNDABOUT;
            instruction = "进入环岛";
        }
        return new Guidance(turn, distance, instruction);
    }

    Maneuver resolvedManeuver() {
        if (isArrivalInstruction()) return Maneuver.ARRIVE;
        if (isRoundaboutExitInstruction()) return Maneuver.ROUNDABOUT;
        if (shouldDeferTurn()) return Maneuver.STRAIGHT;
        if (isUTurnInstruction()) return Maneuver.UTURN;
        if (isLeftForwardInstruction()) return Maneuver.SLIGHT_LEFT;
        return maneuverFor(orderTypeNew, maneuverType, turnAngle, turnSide);
    }

    // 老固件只上报旧编号和机动类型。若有新版编号，它必须与组合规则一致。
    private boolean matchesOptionalOrder(int expected) {
        return orderTypeNew < 0 || orderTypeNew == expected;
    }

    boolean isLeftForwardInstruction() {
        // 海江路实车样本：地图显示左前方，盒子却复用了普通左转的新版编号 2。
        return orderType == 7 && maneuverType == 20 && matchesOptionalOrder(2);
    }

    boolean isUTurnInstruction() {
        return orderTypeNew == 19 || isConfirmedUTurn();
    }

    private boolean isConfirmedUTurn() {
        // Apple 地图实车复核：盒子将左掉头上报为转向 6、角度枚举 4、机动 4 和新版编号 8。
        // 单独出现新版编号 8 时仍沿用原映射。
        return orderType == 6 && matchesOptionalOrder(8) && maneuverType == 4 && turnAngle == 4;
    }

    boolean isArrivalInstruction() {
        // 终点帧可用 2/12/15，或带有左右侧提示的 24/25；单独的 15 仍可表示环岛出口。
        return isFinalDestinationStep() || (matchesOptionalOrder(15) && (maneuverType == 24 || maneuverType == 25)
                && (road.startsWith("目的地在你左侧") || road.startsWith("目的地在你右侧")));
    }

    private boolean isFinalDestinationStep() {
        return orderType == 2 && maneuverType == 12 && matchesOptionalOrder(15);
    }

    int approachingDestinationDistance() {
        if (!isArrivalInstruction() || endPending || destinationReached() || destinationDistance == 0) {
            return -1;
        }
        // 最后转弯先报 0，再单独切换到目的地动作；那个 0 不属于目的地阶段。
        return arrivalStepDistance >= 0 ? arrivalStepDistance : destinationDistance;
    }

    boolean isRoundaboutEntryInstruction() {
        // 实车入口帧与第 1 出口复用了新版编号 11，由三字段组合区分。
        return orderType == 14 && maneuverType == 6 && matchesOptionalOrder(11);
    }

    boolean showDestinationPreview() {
        return destinationPreview;
    }

    boolean showArrivalFlag() {
        return arrivalFlag;
    }

    boolean shouldDeferTurn() {
        if (turnPreview) return false;
        if (isRoundaboutEntryInstruction() || isUTurnInstruction()) return true;
        if (turnDistance < 0 || isArrivalInstruction() || isRoundaboutExitInstruction()) return false;
        // 匝道、出口和靠左/靠右行驶要提前选道，只对普通转弯及左/右前方延后预告。
        if (maneuverType == 8 || maneuverType == 9 || maneuverType == 13 || maneuverType == 14
                || road.contains("匝道") || road.contains("出口") || road.contains("高速")
                || road.contains("靠左") || road.contains("靠右")) return false;
        if (orderTypeNew >= 0) return orderTypeNew >= 2 && orderTypeNew <= 5;
        return maneuverType == 1 || maneuverType == 2 || maneuverType == 49 || maneuverType == 50;
    }

    private void updatePreviews(boolean newStep) {
        int turnLimit = isRoundaboutEntryInstruction() ? ROUNDABOUT_ENTRY_PREVIEW_METERS : TURN_PREVIEW_METERS;
        turnPreview = withinPreview(turnDistance, turnLimit, !newStep && turnPreview);
        int remaining = approachingDestinationDistance();
        destinationPreview = withinPreview(remaining, DESTINATION_PREVIEW_METERS, !newStep && destinationPreview);
        arrivalFlag = withinPreview(remaining, ARRIVAL_FLAG_METERS, !newStep && arrivalFlag);
    }

    /** 进入时使用原阈值。仅同一动作的距离小幅回升时保留图标。 */
    private static boolean withinPreview(int meters, int limit, boolean alreadyVisible) {
        return meters >= 0 && meters <= limit + (alreadyVisible ? PREVIEW_HYSTERESIS_METERS : 0);
    }

    /**
     * {@link #maneuver()} 的纯函数形态，便于在纯 JVM 下断言优先级
     * （{@link #update} 依赖 {@code org.json}，无法在单测里构造状态）。
     */
    static Maneuver maneuverFor(int orderTypeNew, int maneuverType, int turnAngle, int turnSide) {
        if (orderTypeNew >= 0) {
            Maneuver rampDirection = Maneuver.directionalRamp(orderTypeNew, maneuverType);
            if (rampDirection != Maneuver.UNKNOWN) return rampDirection;
            Maneuver byOrderType = Maneuver.fromOrderTypeNew(orderTypeNew);
            if (byOrderType != Maneuver.UNKNOWN) return byOrderType;
        }
        if (maneuverType >= 0) {
            Maneuver byManeuverType = Maneuver.fromManeuverType(maneuverType);
            if (byManeuverType != Maneuver.UNKNOWN) return byManeuverType;
        }
        if (turnAngle > 15 && turnAngle <= 180) {
            return turnAngle > 110 ? Maneuver.SHARP_RIGHT
                    : turnAngle > 60 ? Maneuver.RIGHT : Maneuver.SLIGHT_RIGHT;
        }
        if (turnAngle >= 180 && turnAngle <= 345) {
            float left = 360f - turnAngle;
            return left > 110 ? Maneuver.SHARP_LEFT
                    : left > 60 ? Maneuver.LEFT : Maneuver.SLIGHT_LEFT;
        }
        // 最后一档：TurnSide 的左右语义存疑（两个样本互相矛盾，见 Maneuver 类注释），
        // 只在这里给出朴素方向，不再用于区分掉头/环岛/直行。
        if (turnSide == 1) return Maneuver.RIGHT;
        if (turnSide == 2) return Maneuver.LEFT;
        return Maneuver.UNKNOWN;
    }

    /** 原始字段 + 解析结果的单行摘要，供设置页对照车机屏幕排查图标问题。 */
    String debugLine() {
        return "OrderTypeNew=" + orderTypeNew
                + " · TurnAngle=" + turnAngle
                + " · TurnSide=" + turnSide
                + " · ManeuverType=" + maneuverType
                + " → " + maneuver().label();
    }

    /** 多行文本，用于「仪表导航」设置页与日志。 */
    String text() {
        StringBuilder text = new StringBuilder("导航");
        String primary = primaryLine();
        String secondary = secondaryLine();
        if (!primary.isEmpty()) text.append('\n').append(primary);
        if (!secondary.isEmpty()) text.append('\n').append(secondary);
        if (!destination.isEmpty() && !destination.equals(secondary)) {
            text.append("\n目的地：").append(destination);
        }
        if (primary.isEmpty() && secondary.isEmpty()) {
            text.append('\n').append(status);
        }
        return text.toString();
    }

    /** 距离格式化，与原版 {@code util/n0.b(int)} 一致。 */
    static String distance(int meters) {
        if (meters < 0) return "";
        return distanceValue(meters) + (meters < 1000 ? "m" : "km");
    }

    static String distanceValue(int meters) {
        if (meters < 0) return "";
        if (meters < 1000) return String.valueOf(meters);
        if (meters % 1000 == 0) return String.valueOf(meters / 1000);
        return String.format(java.util.Locale.ROOT, "%.1f", meters / 1000.0);
    }

    /** 时间格式化，与原版 {@code util/n0.c(int)} 一致。 */
    static String duration(int seconds) {
        if (seconds < 0) return "";
        if (seconds < 60) return seconds + "秒";
        if (seconds < 3600) {
            int minutes = seconds / 60;
            int rest = seconds % 60;
            return rest == 0 ? minutes + "分钟" : minutes + "分钟" + rest + "秒";
        }
        int hours = seconds / 3600;
        int minutes = (seconds % 3600) / 60;
        int rest = seconds % 60;
        StringBuilder text = new StringBuilder(hours + "小时");
        if (minutes > 0) text.append(minutes).append("分钟");
        if (rest > 0) text.append(rest).append("秒");
        return text.toString();
    }

    // ---- 容错解析 ----

    /** 空串/非字符串视为「未更新」，保留旧值。 */
    private static String string(JSONObject data, String key, String previous) {
        if (!data.has(key)) return previous;
        Object value = data.opt(key);
        if (!(value instanceof String)) return previous;
        String text = ((String) value).trim();
        return text.isEmpty() ? previous : text;
    }

    /** {@code -1}、非数字、超出 int 范围都视为「未更新」，保留旧值。 */
    private static int number(JSONObject data, String key, int previous) {
        if (!data.has(key)) return previous;
        Object value = data.opt(key);
        double parsed;
        if (value instanceof Number) {
            parsed = ((Number) value).doubleValue();
        } else if (value instanceof String) {
            try {
                parsed = Double.parseDouble(((String) value).trim());
            } catch (NumberFormatException exception) {
                return previous;
            }
        } else {
            return previous;
        }
        if (Double.isNaN(parsed) || parsed < -1 || parsed > Integer.MAX_VALUE
                || parsed != Math.rint(parsed)) {
            return previous;
        }
        return parsed == -1 ? previous : (int) parsed;
    }
}
