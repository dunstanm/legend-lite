// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.base;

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

    /** {@code principal}, as Kerberos names them ({@code alice@EXAMPLE.COM}); {@code ticket} null where they handed none
     *  on. */
    public Caller(String principal, @Nullable GSSCredential ticket) {
        this.principal = principal;
        this.ticket = ticket;
    }

    /** Their name as Kerberos says it, for a refusal's words. */
    public String principal() {
        return principal;
    }

    /** Whether they handed a ticket on: without one no session opens as them. */
    public boolean handedOn() {
        return ticket != null;
    }

    /** The database user they ask to be: their name without its realm. The database holds it against the ticket. */
    public String user() {
        int realm = principal.lastIndexOf('@');
        return realm < 0 ? principal : principal.substring(0, realm);
    }

    /** {@code work} done on this thread with the ticket they handed on, and no other: never the process's own. A
     *  thread {@code work} starts has none. */
    public <T> T with(Callable<T> work) throws Exception {
        Subject subject = new Subject();
        subject.getPrivateCredentials().add(java.util.Objects.requireNonNull(ticket, "no ticket was handed on"));
        try {
            return Subject.callAs(subject, work);
        } catch (CompletionException e) {
            if (e.getCause() instanceof Exception failed) {
                throw failed;
            }
            throw e;
        }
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
