/*
 * jterm — a Java terminal emulator.
 * Copyright (C) 2026 Mark Moses
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 *
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package com.katmoda.jterm.app;

/**
 * The training run that records the AOT cache shipped with every installer
 * ({@code docs/superpowers/specs/2026-11-24-startup-aot-cache-design.md}). With
 * {@code -Djterm.aotTraining=true}, jterm starts as usual and leaves through
 * {@code MainWindow.shutdown()} once the first terminal pane has been open for
 * {@link #SETTLE_MILLIS}: long enough for the shell to print its prompt and the pane to paint it,
 * so those classes are in the cache too. The pane counts whether or not its shell is still alive:
 * inside a Flatpak build sandbox the host shell can't start ({@code flatpak-spawn --host} has no
 * portal there), and a recording of everything else is still worth having. Training is not a
 * test. Everything a user opens later (RDP, dialogs) stays out of it on purpose: whatever the
 * cache holds is loaded at every start.
 *
 * <p>The switch can only make jterm exit; it takes no other value and changes nothing saved. It
 * must end jterm from inside: the JVM writes the recording only at a clean exit, and on Windows the
 * jpackage launcher runs the JVM as a child process that a close request from outside never reaches
 * cleanly (measured). The packaging scripts run it with an empty throwaway configuration.
 *
 * <p>The decision is a pure function of times ({@link #decide}) so it is unit-tested; the Swing
 * timer that polls it lives in {@code MainWindow}.
 */
final class AotTraining {

    /** The system property that turns training on; only the value {@code true} counts. */
    static final String PROPERTY = "jterm.aotTraining";

    /** How long the first terminal pane must have been open before the run counts as complete. */
    static final long SETTLE_MILLIS = 3_000;

    /** A run with no terminal pane by then has failed (CI then fails, not hangs). */
    static final long TIMEOUT_MILLIS = 60_000;

    /** How often {@code MainWindow} asks. */
    static final int POLL_MILLIS = 250;

    /** Exit status of a run that failed: the packaging script stops on it. */
    static final int FAILED_EXIT_STATUS = 3;

    /**
     * The whole run's limit, from {@code main}: past it the watchdog ends the run as failed. Above
     * {@link #TIMEOUT_MILLIS} + {@link #SETTLE_MILLIS} so the pane-based verdict decides when it
     * can.
     */
    static final long WATCHDOG_MILLIS = 120_000;

    enum Verdict {
        WAIT, DONE, FAILED
    }

    private AotTraining() {
    }

    /** Whether this run is a training run. Read once, by {@link Main}. */
    static boolean requested() {
        return "true".equals(System.getProperty(PROPERTY));
    }

    /**
     * Makes success the only way a training run exits 0. Without it, a start that never showed a
     * window (measured: {@code HeadlessException} with no desktop session) let AWT shut down by
     * itself and the JVM exit 0, so the packaging script recorded and "verified" a cache of a
     * broken start. This non-daemon thread keeps the JVM alive until the run either completes
     * ({@code System.exit(0)} from {@code MainWindow}) or reaches {@link #WATCHDOG_MILLIS}.
     */
    static void startWatchdog() {
        Thread t = new Thread(() -> {
            try {
                Thread.sleep(WATCHDOG_MILLIS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            fail("did not complete in " + WATCHDOG_MILLIS / 1000 + " s");
        }, "aot-training-watchdog");
        t.setDaemon(false);
        t.start();
    }

    /** Ends a training run as failed. Any thread. */
    static void fail(String why) {
        System.err.println("AOT training run failed: " + why);
        System.exit(FAILED_EXIT_STATUS);
    }

    /**
     * @param startedAt        when training began to watch (after the window was shown)
     * @param paneOpenAt       since when the first terminal pane has been open, or {@code null}
     *                         while there is none
     * @param now              the current time, same clock
     */
    static Verdict decide(long startedAt, Long paneOpenAt, long now) {
        if (paneOpenAt != null && now - paneOpenAt >= SETTLE_MILLIS) {
            return Verdict.DONE;
        }
        if (now - startedAt >= TIMEOUT_MILLIS) {
            return Verdict.FAILED;
        }
        return Verdict.WAIT;
    }
}
