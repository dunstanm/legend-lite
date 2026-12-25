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
import javax.security.auth.kerberos.KeyTab;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;

/**
 * THE SERVER'S OWN KERBEROS KEY ({@code --kerberos-keytab}), which checks the ticket a request carries
 * ({@code Authorization: Negotiate}, SPNEGO) and does nothing else: the server signs in nowhere with it.
 */
final class KerberosKey {

    private static final String SCHEME = "Negotiate ";

    private final Subject server = new Subject();

    private KerberosKey(Path keytab) {
        server.getPrivateCredentials().add(KeyTab.getUnboundInstance(keytab.toFile()));
    }

    /** The key {@code keytab} holds, a file that must be there; none for null. */
    static @Nullable KerberosKey in(@Nullable String keytab) {
        if (keytab == null) {
            return null;
        }
        Path file = Path.of(keytab).toAbsolutePath();
        if (!Files.isRegularFile(file) || !Files.isReadable(file)) {
            throw new IllegalArgumentException("--kerberos-keytab " + keytab + ": no such file, or not one this server"
                    + " may read");
        }
        return new KerberosKey(file);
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
            return Subject.callAs(server, () -> accepted(ticket, proof));
        } catch (IllegalArgumentException | CompletionException e) {
            return Caller.unproven("", "this request's Kerberos ticket is not one this server takes: it is forged, ended, was"
                    + " sent before or is for another service");
        }
    }

    private static Caller accepted(byte[] ticket, Consumer<String> proof) throws GSSException {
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
            return context.getCredDelegState() ? Caller.of(principal, context.getDelegCred())
                    : Caller.unproven(principal, "the ticket of " + principal + " was not handed on: ask for a forwardable one (kinit"
                            + " -f), let the client hand it on (curl --delegation always, or a browser's list of sites it delegates to), and have the login server trust"
                            + " this server's account to use it");
        } finally {
            context.dispose();
        }
    }
}
