package com.systemmonitor.root;

import android.os.ParcelFileDescriptor;

import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.TimeUnit;

/**
 * Shizuku UserService: executes shell commands as the Shizuku server's
 * user (shell uid 2000, or uid 0 when Shizuku itself runs as root).
 *
 * <p>Shizuku instantiates this class by name in a separate process
 * (app_process), so the class name must survive R8 — proguard-rules.pro
 * keeps {@code com.systemmonitor.root.**}. The service is stateless:
 * every {@link #exec} runs a fresh {@code sh -c}, which matches how all
 * callers use the shell (self-contained batched scripts, no session
 * state).</p>
 */
public class ShellService extends IShellService.Stub {
    private static final long TIMEOUT_SECONDS = 20;

    @Override
    public int exec(String cmd, ParcelFileDescriptor stdout, ParcelFileDescriptor stderr) {
        Process process = null;
        try {
            process = new ProcessBuilder("sh", "-c", cmd).start();
            Thread outThread = pump(process.getInputStream(), stdout);
            Thread errThread = pump(process.getErrorStream(), stderr);
            boolean finished = process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                joinQuietly(outThread);
                joinQuietly(errThread);
                return 124; // timeout, same convention as `timeout(1)`
            }
            joinQuietly(outThread);
            joinQuietly(errThread);
            return process.exitValue();
        } catch (Throwable t) {
            return -1;
        } finally {
            if (process != null) {
                process.destroy();
            }
            closeQuietly(stdout);
            closeQuietly(stderr);
        }
    }

    /** Called by the Shizuku server (transaction 16777114) to stop us. */
    @Override
    public void destroy() {
        System.exit(0);
    }

    private static Thread pump(InputStream in, ParcelFileDescriptor fd) {
        Thread t = new Thread(() -> {
            try (OutputStream os = new FileOutputStream(fd.getFileDescriptor())) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    os.write(buf, 0, n);
                }
                os.flush();
            } catch (IOException ignored) {
                // Client went away or process ended; nothing to do.
            }
        }, "shellservice-pump");
        t.setDaemon(true);
        t.start();
        return t;
    }

    private static void joinQuietly(Thread t) {
        try {
            t.join(2000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void closeQuietly(ParcelFileDescriptor fd) {
        if (fd != null) {
            try {
                fd.close();
            } catch (IOException ignored) {
            }
        }
    }
}
