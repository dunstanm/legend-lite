// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.exec;

import com.legend.base.RunControl;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The one place that waits ({@link Wait}), its four endings each shown on a thing two requests share (a pool of
 *  tokens, taken by {@code ready} and put back by {@code change}): got, in the order asked; busy; the run stopped; the
 *  server stopping. A turn's own cases are {@link KeptSessionTurnTest}'s. */
class WaitTest {

    /** A shared thing: tokens a waiter takes one of, under the wait's guard. */
    private static final class Tokens {
        final Wait wait = new Wait();
        final ArrayDeque<String> free = new ArrayDeque<>();

        Tokens(String... tokens) {
            free.addAll(List.of(tokens));
        }

        String take(RunControl control, Duration busy) {
            return wait.until(free::pollFirst, control, busy, "every token is in another request's use");
        }

        void back(String token) {
            wait.change(() -> free.add(token));
        }
    }

    /** Waits until {@code t} waits (a waiter reads its run's control every 100 ms: a timed wait). */
    private static void awaitWaiting(Thread t) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (t.getState() != Thread.State.TIMED_WAITING) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError(t.getName() + " never waited: " + t.getState());
            }
            Thread.sleep(1);
        }
    }

    /** Got: a thread finding the thing free has it at once, with no control and no bound; waiters are served in the
     *  order they asked, one for each token put back. */
    @Test
    void got_atOnceWhereFree_andInTheOrderAskedWhereNot() throws Exception {
        Tokens tokens = new Tokens("a", "b");
        assertEquals("a", tokens.take(null, null));
        assertEquals("b", tokens.take(null, null));
        List<Integer> served = Collections.synchronizedList(new ArrayList<>());
        List<Thread> waiters = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            int n = i;
            Thread t = new Thread(() -> {
                tokens.take(null, null);
                served.add(n);
            }, "waiter-" + i);
            t.start();
            awaitWaiting(t);   // each asks once the one before it waits: the order asked is 0, 1, 2, 3
            waiters.add(t);
        }
        for (int i = 0; i < 4; i++) {
            tokens.back("t" + i);
            waiters.get(i).join(10_000);
            assertEquals(i + 1, served.size(), "one waiter served for one token put back");
        }
        assertEquals(List.of(0, 1, 2, 3), served);
    }

    /** Busy: a waiter not served within the caller's bound is refused, told to ask again after the same time, and gives
     *  up its place; the waiter behind it, with a longer bound, is the next served. */
    @Test
    void busy_pastTheBound_andTheNextKeepsItsPlace() throws Exception {
        Tokens tokens = new Tokens("a");
        tokens.take(null, null);
        Duration bound = Duration.ofMillis(250);
        Throwable[] met = new Throwable[1];
        Thread refused = new Thread(() -> {
            try {
                tokens.take(null, bound);
            } catch (Throwable t) {
                met[0] = t;
            }
        }, "refused");
        refused.start();
        awaitWaiting(refused);
        String[] got = new String[1];
        Thread next = new Thread(() -> got[0] = tokens.take(null, Duration.ofSeconds(30)), "next");
        next.start();
        awaitWaiting(next);
        refused.join(10_000);
        assertTrue(met[0] instanceof com.legend.error.Busy b && b.retryAfter().equals(bound)
                && b.getMessage().contains("every token is in another request's use"), String.valueOf(met[0]));
        tokens.back("a");
        next.join(10_000);
        assertEquals("a", got[0], "the waiter behind the refused one is served");
    }

    /** The run stopped, and the server stopping: a waiter's control is read while it waits, and its stop ends the wait
     *  with the stop's own reason, whatever bound it has left. */
    @Test
    void stopped_withTheRunsReason_andWithTheServersStop() throws Exception {
        for (RunControl.Reason why : RunControl.Reason.values()) {
            Tokens tokens = new Tokens();
            RunControl control = new RunControl();
            Throwable[] met = new Throwable[1];
            Thread waiter = new Thread(() -> {
                try {
                    tokens.take(control, Duration.ofSeconds(30));
                } catch (Throwable t) {
                    met[0] = t;
                }
            }, "waiter-" + why);
            waiter.start();
            awaitWaiting(waiter);
            long began = System.nanoTime();
            control.stop(why);
            waiter.join(10_000);
            assertTrue(met[0] instanceof RunControl.Stopped s && s.reason() == why, why + ": " + met[0]);
            assertTrue(System.nanoTime() - began < TimeUnit.SECONDS.toNanos(5), why + ": the wait ended with the stop");
        }
    }

    /** A change wakes the waiters at once, not at their next read of the control; what {@code ready} answers is the
     *  waiter's own. */
    @Test
    void aChangeWakesTheWaiter() throws Exception {
        Tokens tokens = new Tokens();
        String[] got = new String[1];
        Thread waiter = new Thread(() -> got[0] = tokens.take(null, null), "waiter");
        waiter.start();
        awaitWaiting(waiter);
        String token = new String("made");
        tokens.back(token);
        waiter.join(10_000);
        assertSame(token, got[0]);
    }
}
