package cn.autoplay.replacement;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/** 按写入顺序保存和导出导航日志。文件操作统一在 IO 队列执行。 */
final class NavigationLogFile {
    static final Executor IO = Executors.newSingleThreadExecutor();
    static final long MAX_FILE_BYTES = 4 * 1024 * 1024;

    private final File directory;
    private final File previous;
    private final File current;

    NavigationLogFile(File filesDir) {
        directory = new File(filesDir, "navigation-logs");
        previous = new File(directory, "navigation-previous.txt");
        current = new File(directory, "navigation.txt");
    }

    void append(String entry) throws IOException {
        byte[] bytes = (entry + "\n\n").getBytes(StandardCharsets.UTF_8);
        if (!directory.isDirectory() && !directory.mkdirs()) {
            throw new IOException("无法创建导航日志目录");
        }
        if (current.length() + bytes.length > MAX_FILE_BYTES && current.isFile()) {
            if (!current.renameTo(previous)) {
                throw new IOException("无法轮换导航日志文件");
            }
        }
        try (FileOutputStream output = new FileOutputStream(current, true)) {
            output.write(bytes);
        }
    }

    boolean hasData() {
        return previous.length() > 0 || current.length() > 0;
    }

    void copyTo(OutputStream destination) throws IOException {
        byte[] buffer = new byte[8192];
        copy(previous, destination, buffer);
        copy(current, destination, buffer);
    }

    private static void copy(File file, OutputStream destination, byte[] buffer) throws IOException {
        if (!file.isFile()) return;
        try (FileInputStream input = new FileInputStream(file)) {
            int count;
            while ((count = input.read(buffer)) != -1) {
                destination.write(buffer, 0, count);
            }
        }
    }
}
