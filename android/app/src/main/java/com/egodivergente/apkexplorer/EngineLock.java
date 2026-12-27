package com.egodivergente.apkexplorer;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.StandardOpenOption;

/**
 * One session per phone. The app (through Shizuku) and an agent (through the shell) run the engine in different
 * processes, and Android lets only one UiAutomation client at a time: whoever comes second is refused here, before
 * it touches any folder, instead of failing halfway.
 */
final class EngineLock implements Closeable {
    static final String PATH = "/data/local/tmp/apk-explorer.lock";

    private final FileChannel channel;
    private final FileLock lock;

    private EngineLock(FileChannel channel, FileLock lock) { this.channel = channel; this.lock = lock; }

    /** The lock, or null while another session holds it. Throws only when the lock file cannot be used at all. */
    static EngineLock tryAcquire(File file) throws IOException {
        FileChannel channel = FileChannel.open(file.toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        // Shizuku may run as root and an agent as shell: both must be able to open the same file.
        file.setReadable(true, false);
        file.setWritable(true, false);
        try {
            FileLock lock = channel.tryLock();
            if (lock == null) { channel.close(); return null; }
            return new EngineLock(channel, lock);
        } catch (OverlappingFileLockException e) {
            channel.close();
            return null;
        } catch (IOException | RuntimeException e) {
            channel.close();
            throw e;
        }
    }

    @Override public void close() {
        try { lock.release(); } catch (IOException ignored) { }
        try { channel.close(); } catch (IOException ignored) { }
    }
}
