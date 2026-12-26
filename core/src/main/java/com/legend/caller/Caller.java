// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.caller;

import com.legend.base.Nullable;
import org.ietf.jgss.GSSContext;
import org.ietf.jgss.GSSCredential;
import org.ietf.jgss.GSSException;
import org.ietf.jgss.GSSManager;
import org.ietf.jgss.GSSName;
import org.ietf.jgss.Oid;

import javax.security.auth.Subject;
import java.io.IOException;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletionException;

/**
 * WHO A RUN IS FOR: a person's Kerberos name, and the ticket they handed on or the right to ask for one in their name, with
 * which exec opens the sessions of a
 * connection that says {@code auth: DelegatedKerberos}. A value its door makes for one request and closes after it: the
 * ticket is then gone. Its text names neither.
 */
public final class Caller implements AutoCloseable {

    /** How Java writes the login server's answer that this account may not act for this person at this service: Kerberos's
     *  KDC_ERR_BADOPTION, by its number. */
    private static final String MAY_NOT = "(13)";

    private final String principal;
    private final @Nullable GSSCredential ticket;
    private final @Nullable String unproven;
    private final boolean asked;

    private Caller(String principal, @Nullable GSSCredential ticket, @Nullable String unproven, boolean asked) {
        this.principal = principal;
        this.ticket = ticket;
        this.unproven = unproven;
        this.asked = asked;
    }

    /** {@code principal}, as Kerberos names them ({@code alice@EXAMPLE.COM}), who handed {@code ticket} on. */
    public static Caller of(String principal, GSSCredential ticket) {
        return new Caller(principal, ticket, null, false);
    }

    /** {@code principal}, for whom {@code right} asks the login server for a ticket to each service: it may say no
     *  ({@link #refusedAt}). */
    public static Caller askedFor(String principal, GSSCredential right) {
        return new Caller(principal, right, null, true);
    }

    /** Someone who sent a ticket no session can be opened with, and {@code why}: a run that opens none as them goes on.
     *  {@code principal} empty where the ticket does not say who they are. */
    public static Caller unproven(String principal, String why) {
        return new Caller(principal, null, why, false);
    }

    /** Whether their ticket says who they are. */
    public boolean known() {
        return !principal.isEmpty();
    }

    /** Why no session can be opened as them, or null where one can. */
    public @Nullable String unproven() {
        return unproven;
    }

    /** Why no session can be opened as them at {@code service} ({@code postgres/db.example.com}), as the login server says
     *  when asked for a ticket to it in their name; null where one can, and where they handed their own on.
     *  @throws IOException where it gave none for another reason, in its words: it is down, or knows no such service */
    public @Nullable String refusedAt(String service) throws IOException {
        if (!asked) {
            return null;
        }
        try {
            return with(() -> {
                GSSManager kerberos = GSSManager.getInstance();
                GSSContext context = kerberos.createContext(kerberos.createName(service.replaceFirst("/", "@"),
                        GSSName.NT_HOSTBASED_SERVICE), new Oid("1.2.840.113554.1.2.2"), ticket, GSSContext.DEFAULT_LIFETIME);
                try {
                    context.initSecContext(new byte[0], 0, 0);
                    return null;
                } finally {
                    context.dispose();
                }
            });
        } catch (CompletionException e) {
            if (!(e.getCause() instanceof GSSException)) {
                throw e;
            }
            String none = "the company's login server gave this server no ticket to " + service + " in the name of "
                    + principal + ": ";
            String said = String.valueOf(e.getCause().getMessage());
            if (!said.contains(MAY_NOT)) {
                throw new IOException(none + said, e.getCause());
            }
            return none + "have an administrator put " + service + " on the list of services this server's account may act for"
                    + " people towards; it gives none for a person marked as never to be acted for";
        }
    }

    /** The database user they ask to be: their name without its realm. The database holds it against the ticket. */
    public String user() {
        int realm = principal.lastIndexOf('@');
        return realm < 0 ? principal : principal.substring(0, realm);
    }

    /** {@code work} done on this thread with their ticket, and no other: never the process's own. A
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
