package cn.autoplay.replacement;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 用户选择的本地镜像。确认和传输共用同一份只读快照，不再打开外部 URI。 */
final class LocalFirmware implements Closeable {
    private static final Pattern NAME = Pattern.compile(
            "(A15W|Auto_Box)_Update(?:_(\\d{4}\\.\\d{2}\\.\\d{2}\\.\\d{4}))?\\.img",
            Pattern.CASE_INSENSITIVE);

    // 选择文件期间可能换盒子，即使是同型号也不能沿用上一次确认。
    static final class Target {
        final BoxProtocolSession session;
        final BoxModel model;
        final String version;
        private final String uuid;

        Target(ConnectionService service) {
            session = service.getSession();
            model = service.boxModel();
            version = service.boxVersion;
            uuid = service.boxUuid;
        }

        boolean matches(ConnectionService service) {
            return service != null && session != null && session == service.getSession()
                    && session.isProtocolReady() && model != BoxModel.UNKNOWN && model == service.boxModel()
                    && version != null && !version.isEmpty() && version.equals(service.boxVersion)
                    && (uuid == null || uuid.isEmpty() || uuid.equals(service.boxUuid));
        }
    }

    final Target target;
    final String name;
    final String version;
    final int size;
    final InputStream input;

    private LocalFirmware(Target target, String name, String version, int size, InputStream input) {
        this.target = target;
        this.name = name;
        this.version = version;
        this.size = size;
        this.input = input;
    }

    static String checkName(String name, BoxModel model) throws IOException {
        Matcher match = NAME.matcher(name == null ? "" : name);
        if (!match.matches() || model == BoxModel.UNKNOWN || BoxModel.resolve(match.group(1), "") != model) {
            String expected = model == BoxModel.CCPA ? "A15W_Update" : "Auto_Box_Update";
            throw new IOException("请选择与 " + model.label + " 匹配的 " + expected
                    + ".img 或带版本号的同名固件。请勿通过改名混用不同型号的固件。");
        }
        String version = match.group(2);
        if (version != null) {
            BoxModel known = BoxModel.resolve("", version);
            if (known != BoxModel.UNKNOWN && known != model) throw new IOException("固件版本与盒子型号不符");
        }
        return version;
    }

    static LocalFirmware open(Context context, Uri uri, Target target) throws IOException {
        ContentResolver resolver = context.getContentResolver();
        String name = uri.getLastPathSegment();
        long expected = -1;
        if (ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())) {
            try (Cursor cursor = resolver.query(uri, new String[]{OpenableColumns.DISPLAY_NAME,
                    OpenableColumns.SIZE}, null, null, null)) {
                if (cursor != null && cursor.moveToFirst()) {
                    int label = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                    int size = cursor.getColumnIndex(OpenableColumns.SIZE);
                    if (label >= 0 && !cursor.isNull(label)) name = cursor.getString(label);
                    if (size >= 0 && !cursor.isNull(size)) expected = cursor.getLong(size);
                }
            } catch (IllegalArgumentException | UnsupportedOperationException ignored) {
                // 部分旧文件管理器只支持 openInputStream。
            }
        } else if (ContentResolver.SCHEME_FILE.equals(uri.getScheme()) && uri.getPath() != null) {
            File file = new File(uri.getPath());
            if (!file.isFile()) throw new IOException("请先将固件保存为本地文件");
            expected = file.length();
        } else {
            throw new IOException("请选择本地 .img 固件");
        }
        String version = checkName(name, target.model);
        if (expected > BoxProtocolSession.MAX_FIRMWARE_SIZE) throw new IOException("固件不能超过 50 MB");
        File cache = File.createTempFile("box-update-", ".tmp", context.getCacheDir());
        try {
            int count;
            try (InputStream input = resolver.openInputStream(uri);
                 FileOutputStream output = new FileOutputStream(cache)) {
                if (input == null) throw new IOException("无法打开固件文件");
                count = copy(input, output, expected);
            }
            return new LocalFirmware(target, name, version, count, new FileInputStream(cache));
        } finally {
            // Android 上删除目录项后，已打开的只读描述符仍然可读，关闭后自动释放空间。
            cache.delete();
        }
    }

    static int copy(InputStream input, java.io.OutputStream output, long expected) throws IOException {
        byte[] bytes = new byte[32768];
        int count = 0;
        int prefix = 0;
        boolean binary = false;
        int n;
        while ((n = input.read(bytes)) != -1) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("已取消读取固件");
            if (n > BoxProtocolSession.MAX_FIRMWARE_SIZE - count) throw new IOException("固件不能超过 50 MB");
            for (int i = 0; i < n && count + i < 512; i++) {
                int value = bytes[i] & 255;
                if (count + i < 4) prefix = (prefix << 8) | value;
                if (value > 127 && value < 255) binary = true;
            }
            output.write(bytes, 0, n);
            count += n;
        }
        if (count == 0) throw new IOException("固件文件为空");
        if (expected >= 0 && count != expected) throw new IOException("固件读取不完整");
        if (prefix == 0x504b0304) throw new IOException("请先解压，再选择 .img 固件");
        if (count < 512 || !binary) throw new IOException("文件过短或格式异常，请重新选择固件");
        return count;
    }

    @Override public void close() {
        try {
            input.close();
        } catch (IOException ignored) { }
    }
}
