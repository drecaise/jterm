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

import static com.katmoda.jterm.app.AotTraining.SETTLE_MILLIS;
import static com.katmoda.jterm.app.AotTraining.TIMEOUT_MILLIS;
import static com.katmoda.jterm.app.AotTraining.Verdict.DONE;
import static com.katmoda.jterm.app.AotTraining.Verdict.FAILED;
import static com.katmoda.jterm.app.AotTraining.Verdict.WAIT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import org.junit.jupiter.api.Test;

class AotTrainingTest {

    @Test
    void waitsWhileNoPaneIsOpen() {
        assertEquals(WAIT, AotTraining.decide(0, null, 1_000));
    }

    @Test
    void waitsUntilThePaneHasSettled() {
        assertEquals(WAIT, AotTraining.decide(0, 500L, 500 + SETTLE_MILLIS - 1));
        assertEquals(DONE, AotTraining.decide(0, 500L, 500 + SETTLE_MILLIS));
    }

    @Test
    void failsWhenNoPaneOpensInTime() {
        assertEquals(WAIT, AotTraining.decide(0, null, TIMEOUT_MILLIS - 1));
        assertEquals(FAILED, AotTraining.decide(0, null, TIMEOUT_MILLIS));
    }

    @Test
    void aPaneThatSettledLateStillCounts() {
        // Open long enough beats the timeout: a slow runner that got there is a good recording.
        long openAt = TIMEOUT_MILLIS - 1_000;
        assertEquals(DONE, AotTraining.decide(0, openAt, TIMEOUT_MILLIS + SETTLE_MILLIS));
    }

    @Test
    void aPaneThatOpenedAtTheDeadlineIsNotSettled() {
        assertEquals(FAILED, AotTraining.decide(0, TIMEOUT_MILLIS, TIMEOUT_MILLIS + 1));
    }

    @Test
    void onlyTheValueTrueTurnsItOn() {
        String old = System.getProperty(AotTraining.PROPERTY);
        try {
            System.setProperty(AotTraining.PROPERTY, "yes");
            assertFalse(AotTraining.requested());
            System.clearProperty(AotTraining.PROPERTY);
            assertFalse(AotTraining.requested());
        } finally {
            if (old != null) {
                System.setProperty(AotTraining.PROPERTY, old);
            }
        }
    }
}
