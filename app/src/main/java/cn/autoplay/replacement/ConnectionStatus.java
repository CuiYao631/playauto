package cn.autoplay.replacement;

import android.content.Context;
import android.widget.TextView;

final class ConnectionStatus {
    private ConnectionStatus() { }

    static final int STATE_IDLE = 0;
    static final int STATE_OK = 1;
    static final int STATE_WAIT = 2;
    static final int STATE_ERROR = 3;

    /** Maps a free-form status message to the new state; unknown messages keep the current one. */
    interface Classifier {
        int classify(String message, int current);
    }

    static int classifyBox(String message, int current) {
        // 音频、图标、视频解码都是「链路已建立」之后的功能问题，
        // 拔插盒子也无法解决，不能据此把首页判定成「CarPlay初始化失败」。
        if (message.contains("音频") || message.contains("图标") || message.contains("解码")) {
            return current;
        }
        if (containsAny(message, "失败", "未通过", "无效", "异常", "未响应", "未加载", "已中断", "无法绑定")) {
            return STATE_ERROR;
        }
        if (containsAny(message, "未连接", "已断开", "未检测到支持的 USB 设备", "USB 设备已拔出")) {
            return STATE_IDLE;
        }
        if (containsAny(message, "握手完成", "Legacy CMD_OPEN", "视频帧")) {
            return STATE_OK;
        }
        if (containsAny(message, "等待", "USB 通道已建立", "重发", "已发送", "正在")) {
            return STATE_WAIT;
        }
        return current;
    }

    static int classifyPhone(String message, int current) {
        if (message.contains("麦克风") && !message.contains("失败")) {
            return current;
        }
        if (containsAny(message, "失败", "异常")) {
            return STATE_ERROR;
        }
        if (containsAny(message, "未连接", "已断开", "等待手机连接", "等待盒子状态", "没有已配对手机")) {
            return STATE_IDLE;
        }
        if (containsAny(message, "已连接", "工作中")) {
            return STATE_OK;
        }
        if (containsAny(message, "等待", "已检测到", "唤醒", "连接阶段", "正在连接手机")) {
            return STATE_WAIT;
        }
        return current;
    }

    private static boolean containsAny(String message, String... keywords) {
        for (String keyword : keywords) {
            if (message.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    /** Off-screen holder of the latest status message; the UI only shows its state as an icon. */
    static final class StatusText extends TextView {
        private final Classifier classifier;
        private int state = STATE_IDLE;
        private Runnable onChange;

        StatusText(Context context, Classifier classifier) {
            super(context);
            this.classifier = classifier;
        }

        void setOnChange(Runnable onChange) {
            this.onChange = onChange;
        }

        int getState() {
            return state;
        }

        @Override
        public void setText(CharSequence text, BufferType type) {
            super.setText(text, type);
            if (classifier == null) {
                return;
            }
            state = classifier.classify(text == null ? "" : text.toString(), state);
            if (onChange != null) {
                onChange.run();
            }
        }
    }
}
