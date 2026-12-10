package cn.autoplay.replacement;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;

final class LogFileExport {
    static final String DIRECTORY = Environment.DIRECTORY_DOWNLOADS + "/PlayAuto";

    private LogFileExport() { }

    interface Snapshot {
        boolean writeTo(OutputStream output) throws IOException;
    }

    static boolean save(Context context, String name, Snapshot source) throws IOException {
        if (Build.VERSION.SDK_INT >= 29) {
            return Api29.save(context.getContentResolver(), name, source);
        }
        File folder = new File(Environment.getExternalStorageDirectory(), DIRECTORY);
        if (!folder.isDirectory() && !folder.mkdirs()) {
            throw new IOException("无法创建日志导出目录");
        }
        File target = new File(folder, name + ".txt");
        for (int suffix = 2; target.exists(); suffix++) {
            target = new File(folder, name + "-" + suffix + ".txt");
        }
        File temp = File.createTempFile(".playauto-", ".tmp", folder);
        try {
            try (FileOutputStream out = new FileOutputStream(temp)) {
                if (!source.writeTo(out)) return false;
            }
            if (!temp.renameTo(target)) throw new IOException("无法保存日志文件");
            return true;
        } finally {
            if (temp.exists()) temp.delete();
        }
    }

    @android.annotation.TargetApi(29)
    private static final class Api29 {
        static boolean save(ContentResolver resolver, String name, Snapshot source) throws IOException {
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, name + ".txt");
            values.put(MediaStore.MediaColumns.MIME_TYPE, "text/plain");
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, DIRECTORY + "/");
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri downloads = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
            Uri file = resolver.insert(downloads, values);
            if (file == null) throw new IOException("无法创建日志文件");

            boolean published = false;
            try {
                try (OutputStream out = resolver.openOutputStream(file, "w")) {
                    if (out == null) throw new IOException("无法打开日志文件");
                    if (!source.writeTo(out)) return false;
                }
                values.clear();
                values.put(MediaStore.MediaColumns.IS_PENDING, 0);
                if (resolver.update(file, values, null, null) == 0) {
                    throw new IOException("无法保存日志文件");
                }
                published = true;
                return true;
            } finally {
                if (!published) resolver.delete(file, null, null);
            }
        }
    }
}
