package cn.autoplay.replacement;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileNotFoundException;
import java.util.List;

/**
 * 「导出诊断日志」用的只读文件提供者。
 *
 * <p>为什么不复用 {@link UpdateFileProvider}：那个是为安装 APK 服务的，
 * {@code getType} 写死成 {@code application/vnd.android.package-archive}，
 * 分享文本时接收方会当成 APK 处理；而且它只认 {@code filesDir} 根目录的一层文件。
 *
 * <p>这里刻意把可读范围限制在两个应用私有目录内：分享出去的 {@code content://}
 * 只能打开本应用自己写出的日志，不能借它读任意路径。
 */
public class LogShareProvider extends ContentProvider {

    static final String AUTHORITY = "cn.autoplay.replacement.logs";
    /** 对应 {@code getFilesDir()}。 */
    static final String ROOT_INTERNAL = "files";
    /** 对应 {@code getExternalFilesDir(null)}，USB 连电脑即可拷走。 */
    static final String ROOT_EXTERNAL = "external-files";

    /**
     * 把应用私有目录内的文件映射成可分享的 {@code content://} URI。
     *
     * <p>文件不在这两个目录内时返回 {@code null}，调用方应改用 {@code file://}
     * 或直接提示路径。
     */
    static Uri uriFor(Context context, File file) {
        if (context == null || file == null) return null;
        String path = file.getAbsolutePath();

        File external = context.getExternalFilesDir(null);
        if (external != null) {
            String base = external.getAbsolutePath();
            if (path.startsWith(base + File.separator)) {
                return build(ROOT_EXTERNAL, path.substring(base.length()));
            }
        }
        File internal = context.getFilesDir();
        if (internal != null) {
            String base = internal.getAbsolutePath();
            if (path.startsWith(base + File.separator)) {
                return build(ROOT_INTERNAL, path.substring(base.length()));
            }
        }
        return null;
    }

    private static Uri build(String root, String relative) {
        Uri.Builder builder = new Uri.Builder()
                .scheme("content")
                .authority(AUTHORITY)
                .appendPath(root);
        for (String segment : relative.split(File.separator)) {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)) continue;
            builder.appendPath(segment);
        }
        return builder.build();
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        File file = resolve(uri);
        if (file == null || !file.isFile()) {
            throw new FileNotFoundException(String.valueOf(uri));
        }
        // 无论调用方传什么 mode 都只给只读，日志不允许被外部改写
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    /** 把 URI 还原成真实文件；任何越界尝试都返回 {@code null}。 */
    private File resolve(Uri uri) {
        List<String> segments = uri.getPathSegments();
        if (segments == null || segments.isEmpty()) return null;

        String root = segments.get(0);
        File base;
        if (ROOT_INTERNAL.equals(root)) {
            base = getContext().getFilesDir();
        } else if (ROOT_EXTERNAL.equals(root)) {
            base = getContext().getExternalFilesDir(null);
        } else {
            return null;
        }
        if (base == null) return null;

        File current = base;
        for (int index = 1; index < segments.size(); index++) {
            String segment = segments.get(index);
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)) return null;
            current = new File(current, segment);
        }
        return current;
    }

    @Override
    public String getType(Uri uri) {
        File file = resolve(uri);
        if (file == null) return "application/octet-stream";
        String name = file.getName().toLowerCase(java.util.Locale.US);
        if (name.endsWith(".txt") || name.endsWith(".log")) return "text/plain";
        if (name.endsWith(".json")) return "application/json";
        return "application/octet-stream";
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
