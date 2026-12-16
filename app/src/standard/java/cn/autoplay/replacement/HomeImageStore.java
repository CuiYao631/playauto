package cn.autoplay.replacement;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.net.Uri;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

final class HomeImageStore {
    static final Executor IO = Executors.newSingleThreadExecutor();
    private static final int MAX_FILE_BYTES = 32 * 1024 * 1024;
    private static final int MAX_DECODE_PIXELS = 2 * 1024 * 1024;
    private static final int MAX_DECODE_EDGE = 2560;

    enum Slot {
        DISCONNECTED("设备未连接", "home_disconnected.custom"),
        CONNECTED("设备已连接", "home_connected.custom");

        final String label;
        final String fileName;

        Slot(String label, String fileName) {
            this.label = label;
            this.fileName = fileName;
        }
    }

    static boolean hasCustom(Context context, Slot slot) {
        return file(context, slot).isFile();
    }

    static Bitmap loadCustom(Context context, Slot slot) {
        File custom = file(context, slot);
        return custom.isFile() ? decode(custom) : null;
    }

    static Bitmap readSelection(Context context, Uri uri) throws IOException {
        File staged = File.createTempFile("home-image-", ".tmp", context.getCacheDir());
        try {
            try (InputStream input = context.getContentResolver().openInputStream(uri);
                    FileOutputStream output = new FileOutputStream(staged)) {
                if (input == null) throw new IOException("无法读取所选文件");
                byte[] buffer = new byte[16 * 1024];
                int total = 0;
                int count;
                while ((count = input.read(buffer)) != -1) {
                    total += count;
                    if (total > MAX_FILE_BYTES) throw new IOException("图片不能超过 32 MB");
                    output.write(buffer, 0, count);
                }
            }
            Bitmap bitmap = decode(staged);
            if (bitmap == null) throw new IOException("无法打开所选图片");
            return bitmap;
        } finally {
            if (staged.exists()) staged.delete();
        }
    }

    static void save(Context context, Slot slot, Bitmap image) throws IOException {
        File staged = File.createTempFile("home-crop-", ".tmp", context.getFilesDir());
        try {
            try (FileOutputStream output = new FileOutputStream(staged)) {
                if (!image.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                    throw new IOException("无法生成裁切图片");
                }
                output.getFD().sync();
            }
            if (!staged.renameTo(file(context, slot))) {
                throw new IOException("无法保存图片");
            }
        } finally {
            if (staged.exists()) staged.delete();
        }
    }

    static void reset(Context context, Slot slot) throws IOException {
        File custom = file(context, slot);
        if (custom.exists() && !custom.delete()) throw new IOException("无法移除自定义图片");
    }

    private static File file(Context context, Slot slot) {
        return new File(context.getFilesDir(), slot.fileName);
    }

    private static Bitmap decode(File image) {
        String path = image.getAbsolutePath();
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(path, options);
        int width = options.outWidth;
        int height = options.outHeight;
        if (width <= 0 || height <= 0) return null;

        options.inJustDecodeBounds = false;
        options.inSampleSize = 1;
        while (Math.max(width, height) > MAX_DECODE_EDGE || (long) width * height > MAX_DECODE_PIXELS) {
            options.inSampleSize *= 2;
            width = width / 2 + width % 2;
            height = height / 2 + height % 2;
        }
        Bitmap bitmap = BitmapFactory.decodeFile(path, options);
        if (bitmap == null) return null;
        Matrix orientation = orientation(path);
        if (orientation.isIdentity()) return bitmap;
        Bitmap oriented = Bitmap.createBitmap(bitmap, 0, 0, bitmap.getWidth(), bitmap.getHeight(),
                orientation, true);
        if (oriented != bitmap) bitmap.recycle();
        return oriented;
    }

    private static Matrix orientation(String path) {
        Matrix matrix = new Matrix();
        try {
            switch (new ExifInterface(path).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                case ExifInterface.ORIENTATION_FLIP_HORIZONTAL: matrix.setScale(-1, 1); break;
                case ExifInterface.ORIENTATION_ROTATE_180: matrix.setRotate(180); break;
                case ExifInterface.ORIENTATION_FLIP_VERTICAL: matrix.setScale(1, -1); break;
                case ExifInterface.ORIENTATION_TRANSPOSE:
                    matrix.setRotate(90);
                    matrix.postScale(-1, 1);
                    break;
                case ExifInterface.ORIENTATION_ROTATE_90: matrix.setRotate(90); break;
                case ExifInterface.ORIENTATION_TRANSVERSE:
                    matrix.setRotate(-90);
                    matrix.postScale(-1, 1);
                    break;
                case ExifInterface.ORIENTATION_ROTATE_270: matrix.setRotate(-90); break;
                default: break;
            }
        } catch (IOException ignored) {
            // Some image formats have no EXIF metadata.
        }
        return matrix;
    }
}
