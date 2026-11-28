package com.systemmonitor.root;

/**
 * Shizuku UserService interface: runs shell commands in the Shizuku
 * server process (shell uid 2000, or uid 0 when Shizuku runs as root).
 * Output is streamed back through pipe file descriptors.
 */
interface IShellService {
    /** Run `sh -c cmd`, streaming stdout/stderr to the given FDs. Returns the exit code (124 on timeout). */
    int exec(String cmd, in ParcelFileDescriptor stdout, in ParcelFileDescriptor stderr) = 1;

    /** Required by Shizuku: called by the server to stop this service. */
    void destroy() = 16777114;
}
