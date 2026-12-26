// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.server;

import com.legend.base.Nullable;
import com.legend.caller.Caller;
import org.ietf.jgss.GSSContext;
import org.ietf.jgss.GSSCredential;
import org.ietf.jgss.GSSException;
import org.ietf.jgss.GSSManager;
import org.ietf.jgss.Oid;

import javax.security.auth.Subject;
import javax.security.auth.kerberos.KerberosTicket;
import javax.security.auth.kerberos.KeyTab;
import javax.security.auth.login.AppConfigurationEntry;
import javax.security.auth.login.Configuration;
import javax.security.auth.login.LoginContext;
import javax.security.auth.login.LoginException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * THE SERVER'S OWN KERBEROS KEY ({@code --kerberos-keytab}), which checks the ticket a request carries
 * ({@code Authorization: Negotiate}, SPNEGO). Alone it does nothing else: the server signs in nowhere with it. With the name of
 * the account it is of ({@code --kerberos-principal}) the server also signs in to the company's login server, which then
 * lets it act for a person who handed nothing on, towards the services it lists for that account (constrained delegation).
 */
final class KerberosKey {

    private static final String SCHEME = "Negotiate ";

    private final Subject server = new Subject();
    private final @Nullable Account account;

    private KerberosKey(Path keytab, @Nullable Account account) {
        server.getPrivateCredentials().add(KeyTab.getUnboundInstance(keytab.toFile()));
        this.account = account;
    }

    /** The key {@code keytab} holds, a file that must be there; none for null. {@code principal}: the account it signs in
     *  as, which must work now; it signs in as none for null. */
    static @Nullable KerberosKey in(@Nullable String keytab, @Nullable String principal) {
        if (keytab == null) {
            if (principal != null) {
                throw new IllegalArgumentException("--kerberos-principal " + principal + " needs the key it signs in with:"
                        + " --kerberos-keytab FILE");
            }
            return null;
        }
        Path file = Path.of(keytab).toAbsolutePath();
        if (!Files.isRegularFile(file) || !Files.isReadable(file)) {
            throw new IllegalArgumentException("--kerberos-keytab " + keytab + ": no such file, or not one this server"
                    + " may read");
        }
        try {
            return new KerberosKey(file, principal == null ? null : new Account(file, principal));
        } catch (LoginException e) {
            throw new IllegalArgumentException("--kerberos-principal " + principal + ": the login server did not sign it in"
                    + " with the key of " + keytab + " (" + e.getMessage() + ")", e);
        }
    }

    /** Who sent {@code authorization}, a request's header: null where it carries no ticket; unproven where the ticket is
     *  forged, ended, sent twice, for another service or not handed on, which only a run that opens a database as them
     *  is refused for. {@code proof} is given the server's half, which a client that
     *  asks who it reached checks. */
    @Nullable Caller caller(@Nullable String authorization, Consumer<String> proof) {
        if (authorization == null || !authorization.regionMatches(true, 0, SCHEME, 0, SCHEME.length())) {
            return null;
        }
        try {
            byte[] ticket = Base64.getDecoder().decode(authorization.substring(SCHEME.length()).strip());
            Subject signedIn = account == null ? null : account.signedIn();
            return Subject.callAs(signedIn == null ? server : signedIn, () -> accepted(ticket, proof));
        } catch (IllegalArgumentException | CompletionException e) {
            return Caller.unproven("", "this request's Kerberos ticket is not one this server takes: it is forged, ended, was"
                    + " sent before or is for another service");
        }
    }

    private Caller accepted(byte[] ticket, Consumer<String> proof) throws GSSException {
        GSSManager kerberos = GSSManager.getInstance();
        GSSCredential key = kerberos.createCredential(null, GSSCredential.INDEFINITE_LIFETIME,
                new Oid("1.3.6.1.5.5.2"), GSSCredential.ACCEPT_ONLY);
        GSSContext context = kerberos.createContext(key);
        try {
            byte[] answer = context.acceptSecContext(ticket, 0, ticket.length);
            if (!context.isEstablished()) {
                throw new GSSException(GSSException.DEFECTIVE_TOKEN);
            }
            if (answer != null) {
                proof.accept(SCHEME + Base64.getEncoder().encodeToString(answer));
            }
            String principal = context.getSrcName().toString();
            if (context.getCredDelegState()) {
                return account == null ? Caller.of(principal, context.getDelegCred())
                        : Caller.askedFor(principal, context.getDelegCred());
            }
            return Caller.unproven(principal, "the ticket of " + principal + " was not handed on: ask for a forwardable one (kinit"
                            + " -f), let the client hand it on (curl --delegation always, or a browser's list of sites it delegates to), and have the login server trust"
                            + " this server's account to use it"
                            + (account == null ? "" : "; and this server's own account is not signed in to ask for one"));
        } finally {
            context.dispose();
        }
    }

    /** THE SERVER'S OWN ACCOUNT, signed in to the company's login server. One request signs it in again when half its
     *  ticket's life is over, the others going on with the one it has; after that life each does so for itself, so none
     *  waits on another. */
    private static final class Account {

        private static final long AGAIN_AFTER_A_FAILURE = 60_000;

        /** Signed in until {@code ends}, and to be signed in again from {@code again}, both in epoch milliseconds. */
        private record Held(Subject subject, long ends, long again) {
        }

        private final Path keytab;
        private final String principal;
        private final AtomicReference<Held> held = new AtomicReference<>();

        Account(Path keytab, String principal) throws LoginException {
            this.keytab = keytab;
            this.principal = principal;
            held.set(signedInNow());
        }

        /** The account with a ticket that holds, or null where the login server gives it none any more. */
        @Nullable Subject signedIn() {
            long now = System.currentTimeMillis();
            Held has = held.get();
            if (now >= has.ends() || now >= has.again() && held.compareAndSet(has,
                    new Held(has.subject(), has.ends(), now + AGAIN_AFTER_A_FAILURE))) {
                try {
                    has = signedInNow();
                    held.set(has);
                } catch (LoginException e) {
                    System.getLogger(Transport.REQUESTS).log(System.Logger.Level.ERROR, "--kerberos-principal " + principal
                            + " is not signed in again: " + e.getMessage());
                }
            }
            return now < has.ends() ? has.subject() : null;
        }

        private Held signedInNow() throws LoginException {
            Subject subject = signIn();
            long now = System.currentTimeMillis();
            long ends = subject.getPrivateCredentials(KerberosTicket.class).stream()
                    .mapToLong(t -> t.getEndTime().getTime()).min().orElse(now);
            return new Held(subject, ends, now + (ends - now) / 2);
        }

        private Subject signIn() throws LoginException {
            LoginContext login = new LoginContext("lite", new Subject(), null, new Configuration() {
                @Override
                public AppConfigurationEntry[] getAppConfigurationEntry(String name) {
                    return new AppConfigurationEntry[] {new AppConfigurationEntry(
                            "com.sun.security.auth.module.Krb5LoginModule",
                            AppConfigurationEntry.LoginModuleControlFlag.REQUIRED, Map.of("useKeyTab", "true", "keyTab",
                                    keytab.toString(), "principal", principal, "storeKey", "true", "isInitiator", "true",
                                    "doNotPrompt", "true"))};
                }
            });
            login.login();
            return login.getSubject();
        }
    }
}
