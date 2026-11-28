package com.systemmonitor.root;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * JVM tests for the pure backend-selection logic: preference parsing and
 * the effective-state decision (selected backend → plain-sh fallback →
 * none). The transports themselves need a device and are not tested here.
 */
public class BackendTest {

    // ---------- preference parsing ----------

    @Test
    public void backendFromPref() {
        assertEquals(Shell.Backend.SHIZUKU, Shell.backendFromPref("shizuku"));
        assertEquals(Shell.Backend.ROOT, Shell.backendFromPref("root"));
        // Unknown / missing values default to Root (the original behavior).
        assertEquals(Shell.Backend.ROOT, Shell.backendFromPref(null));
        assertEquals(Shell.Backend.ROOT, Shell.backendFromPref(""));
        assertEquals(Shell.Backend.ROOT, Shell.backendFromPref("SHIZUKU"));
        assertEquals(Shell.Backend.ROOT, Shell.backendFromPref("su"));
    }

    @Test
    public void prefValueRoundTrips() {
        assertEquals(Shell.Backend.ROOT, Shell.backendFromPref(Shell.prefValue(Shell.Backend.ROOT)));
        assertEquals(Shell.Backend.SHIZUKU, Shell.backendFromPref(Shell.prefValue(Shell.Backend.SHIZUKU)));
    }

    // ---------- effective-state decision ----------

    @Test
    public void rootSelectedAndGranted() {
        assertEquals(Shell.State.ROOT,
                Shell.decideState(Shell.Backend.ROOT, true, false, true));
        // Shizuku availability must not hijack the Root selection.
        assertEquals(Shell.State.ROOT,
                Shell.decideState(Shell.Backend.ROOT, true, true, true));
    }

    @Test
    public void rootSelectedButDeniedFallsBackToSh() {
        assertEquals(Shell.State.FALLBACK,
                Shell.decideState(Shell.Backend.ROOT, false, false, true));
        // Even if Shizuku would work, the user's Root choice is respected:
        // limited data until they grant root or switch backend.
        assertEquals(Shell.State.FALLBACK,
                Shell.decideState(Shell.Backend.ROOT, false, true, true));
    }

    @Test
    public void shizukuSelectedAndReady() {
        assertEquals(Shell.State.SHIZUKU,
                Shell.decideState(Shell.Backend.SHIZUKU, false, true, true));
        assertEquals(Shell.State.SHIZUKU,
                Shell.decideState(Shell.Backend.SHIZUKU, true, true, true));
    }

    @Test
    public void shizukuSelectedButUnavailableFallsBackToSh() {
        assertEquals(Shell.State.FALLBACK,
                Shell.decideState(Shell.Backend.SHIZUKU, false, false, true));
        // Root being available must not hijack the Shizuku selection either.
        assertEquals(Shell.State.FALLBACK,
                Shell.decideState(Shell.Backend.SHIZUKU, true, false, true));
    }

    @Test
    public void nothingAvailableIsNone() {
        assertEquals(Shell.State.NONE,
                Shell.decideState(Shell.Backend.ROOT, false, false, false));
        assertEquals(Shell.State.NONE,
                Shell.decideState(Shell.Backend.SHIZUKU, false, false, false));
    }

    // ---------- privileged helper ----------

    @Test
    public void privilegedStates() {
        assertTrue(Shell.privileged(Shell.State.ROOT));
        assertTrue(Shell.privileged(Shell.State.SHIZUKU));
        assertFalse(Shell.privileged(Shell.State.FALLBACK));
        assertFalse(Shell.privileged(Shell.State.NONE));
        assertFalse(Shell.privileged(null));
    }
}
