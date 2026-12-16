// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.exec;

import com.legend.base.RunControl;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * A RUN'S CONTROL, ITS CONTRACT (the serving path's step 3; D7 and D21 of its plan,
 * docs/records/serving-path-2026-12-11/PLAN.md, ruled 2026-12-13): a stop cancels the statements open then and
 * refuses any after; the run's thread reads the mark between rows; a failure met once stopped is the stop's, with the
 * reason the first stop gave; a mark sends nothing, and the cancels come after it; what undoes the run's own work is
 * neither refused nor watched.
 */
final class RunControlTest {

    @Test
    @DisplayName("a stop cancels the open statements, the last opened first, and the first reason is the run's")
    void aStopCancelsWhatIsOpen() {
        RunControl control = new RunControl();
        List<String> cancelled = new ArrayList<>();
        RunControl.Watch first = control.watch(() -> cancelled.add("first"));
        RunControl.Watch second = control.watch(() -> cancelled.add("second"));
        RunControl.Watch closed = control.watch(() -> cancelled.add("closed"));
        closed.close();
        control.stop(RunControl.Reason.DEADLINE);
        control.stop(RunControl.Reason.GONE);
        assertEquals(List.of("second", "first"), cancelled);
        assertSame(RunControl.Reason.DEADLINE, control.reason());
        first.close();
        second.close();
    }

    @Test
    @DisplayName("once stopped, a run opens no statement and stops at its next row")
    void aStoppedRunGoesNoFurther() {
        RunControl control = new RunControl();
        control.check();
        control.stop(RunControl.Reason.STOPPING);
        RunControl.Stopped refused = assertThrows(RunControl.Stopped.class, () -> control.watch(() -> { }));
        assertSame(RunControl.Reason.STOPPING, refused.reason());
        RunControl.Stopped atRow = assertThrows(RunControl.Stopped.class, control::check);
        assertEquals("the run was stopped: the server is stopping", atRow.getMessage());
    }

    @Test
    @DisplayName("a failure met once stopped is the stop's, the failure its cause, a cancel's failure kept")
    void aFailureOnceStoppedIsTheStops() {
        RunControl control = new RunControl();
        IllegalStateException met = new IllegalStateException("the driver's own words");
        assertNull(control.stoppedBy(met), "a run not stopped keeps its own failure");
        IllegalArgumentException cancelFailed = new IllegalArgumentException("the cancel failed");
        control.watch(() -> {
            throw cancelFailed;
        });
        control.stop(RunControl.Reason.GONE);
        RunControl.Stopped stopped = control.stoppedBy(met);
        assertSame(RunControl.Reason.GONE, stopped.reason());
        assertSame(met, stopped.getCause());
        assertEquals(List.of(cancelFailed), List.of(stopped.getSuppressed()));
        assertSame(stopped, control.stoppedBy(stopped), "a stop met again is the same stop");
    }

    @Test
    @DisplayName("a mark sends nothing; the cancels, sent apart, reach what is open, and say whether any is")
    void aMarkThenItsCancels() {
        RunControl control = new RunControl();
        List<String> cancelled = new ArrayList<>();
        RunControl.Watch open = control.watch(() -> cancelled.add("open"));
        assertThrows(IllegalStateException.class, control::cancelOpen, "no cancel before the run is marked");
        assertEquals(true, control.mark(RunControl.Reason.DEADLINE));
        assertEquals(false, control.mark(RunControl.Reason.GONE), "a second mark is a no-op");
        assertEquals(List.of(), cancelled, "a mark sends nothing");
        assertEquals(true, control.cancelOpen(), "a statement was open");
        assertEquals(true, control.cancelOpen(), "and is cancelled again while it stays open");
        open.close();
        assertEquals(false, control.cancelOpen(), "none is open once it closed");
        assertEquals(List.of("open", "open"), cancelled);
        assertSame(RunControl.Reason.DEADLINE, control.reason());
    }

    @Test
    @DisplayName("what undoes the run's own work is neither refused nor watched once stopped; outside it, the stop holds")
    void undoingOnceStopped() {
        RunControl control = new RunControl();
        control.stop(RunControl.Reason.GONE);
        try (RunControl.Undoing undoing = control.undoing()) {
            control.watch(() -> {
                throw new AssertionError("what undoes the run's work is never cancelled");
            }).close();
            control.check();
        }
        assertThrows(RunControl.Stopped.class, () -> control.watch(() -> { }));
        assertThrows(RunControl.Stopped.class, control::check);
    }
}
