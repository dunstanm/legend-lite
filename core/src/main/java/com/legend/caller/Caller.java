// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.caller;

import com.legend.base.Nullable;
import org.ietf.jgss.GSSCredential;
import org.ietf.jgss.GSSException;

import javax.security.auth.Subject;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletionException;

/**
 * WHO A RUN IS FOR: a person's Kerberos name, and the ticket they handed on, with which exec opens the sessions of a
 * connection that says {@code auth: DelegatedKerberos}. A value its door makes for one request and closes after it: the
 * ticket is then gone. Its text names neither.
 */
public final class Caller implements AutoCloseable {

    private final String principal;
    private final @Nullable GSSCredential ticket;
    private final @Nullable String unproven;

    private Caller(String principal, @Nullable GSSCredential ticket, @Nullable String unproven) {
        this.principal = principal;
        this.ticket = ticket;
        this.unproven = unproven;
    }

    /** {@code principal}, as Kerberos names them ({@code alice@EXAMPLE.COM}), who handed {@code ticket} on. */
    public static Caller of(String principal, GSSCredential ticket) {
        return new Caller(principal, ticket, null);
    }

    /** Someone who sent a ticket no session can be opened with, and {@code why}: a run that opens none as them goes on.
     *  {@code principal} empty where the ticket does not say who they are. */
    public static Caller unproven(String principal, String why) {
        return new Caller(principal, null, why);
    }

    /** Whether their ticket says who they are. */
    public boolean known() {
        return !principal.isEmpty();
    }

    /** Who they are, as Kerberos names them: what is kept for them is told by it from what is kept for anybody else. */
    public String principal() {
        return principal;
    }

    /** Why no session can be opened as them, or null where one can. */
    public @Nullable String unproven() {
        return unproven;
    }

    /** The database user they ask to be: their name without its realm. The database holds it against the ticket. */
    public String user() {
        int realm = principal.lastIndexOf('@');
        return realm < 0 ? principal : principal.substring(0, realm);
    }

    /** {@code work} done on this thread with the ticket they handed on, and no other: never the process's own. A
     *  thread {@code work} starts has none. Its failure is the {@link CompletionException}'s cause. */
    public <T> T with(Callable<T> work) {
        Subject subject = new Subject();
        subject.getPrivateCredentials().add(java.util.Objects.requireNonNull(ticket, "no ticket was handed on"));
        return Subject.callAs(subject, work);
    }

    @Override
    public void close() {
        if (ticket != null) {
            try {
                ticket.dispose();
            } catch (GSSException e) {
                // the ticket is this object's alone, and goes with it
            }
        }
    }

    @Override
    public String toString() {
        return "Caller";
    }
}
