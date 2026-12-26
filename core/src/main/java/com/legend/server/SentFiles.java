// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.server;

import com.legend.base.Nullable;
import com.legend.caller.Caller;
import com.legend.executionplan.DataRef;
import com.legend.executionplan.DataStores;
import com.legend.planner.DeploymentCommand;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * THE FILES PEOPLE SENT TO THE SERVER FOR THEIR LOADS, each by the SHA-256 of its bytes and its sender's alone
 * (docs/designs/2026-12-25-load-and-refresh-from-anywhere.md, step 10). One serves one run: the run takes it, and it is gone
 * when the run ends. One no run took is gone an hour after it came, once another comes, and all are when the server stops.
 */
final class SentFiles implements AutoCloseable {

    private static final System.Logger LOG = System.getLogger(Transport.REQUESTS);

    private static final Duration KEPT = Duration.ofHours(1);

    private record Key(String sender, String digest) {
    }

    private record Kept(Path file, Instant since) {
    }

    private final Clock clock;
    private final Map<Key, Kept> kept = new ConcurrentHashMap<>();

    SentFiles(Clock clock) {
        this.clock = clock;
    }

    /** {@code bytes} kept as {@code who}'s, in place of the same sent before; not where they are not those of the SHA-256
     *  {@code digest}. */
    boolean keep(Caller who, String digest, InputStream bytes) throws IOException {
        Instant now = clock.instant();
        kept.forEach((key, each) -> {
            if (each.since().isBefore(now.minus(KEPT)) && kept.remove(key, each)) {
                delete(each.file());
            }
        });
        // a temporary file is the server's own user's alone to read
        Path file = Files.createTempFile("legend-lite-sent", null);
        boolean its = false;
        try {
            MessageDigest read = DataStores.sha256();
            try (OutputStream out = new DigestOutputStream(Files.newOutputStream(file), read)) {
                bytes.transferTo(out);
            }
            its = HexFormat.of().formatHex(read.digest()).equals(digest);
        } finally {
            Kept gone = its ? kept.put(new Key(who.principal(), digest), new Kept(file, now)) : new Kept(file, now);
            if (gone != null) {
                delete(gone.file());
            }
        }
        return its;
    }

    /** The files {@code command} delivers, taken from those {@code who} sent, for one run of it: where they did not send
     *  one it is refused by name, and nothing is taken. None where nobody knows who asks, whom the run then refuses. */
    Taken take(@Nullable Caller who, DeploymentCommand command) {
        Map<String, Path> taken = new LinkedHashMap<>();
        if (who != null && who.known() && command instanceof DeploymentCommand.Load load) {
            Map<String, DataRef> wanted = new LinkedHashMap<>();
            load.files().forEach((dataset, file) -> {
                if (file instanceof DeploymentCommand.DatasetFile.Handed handed) {
                    DataRef ref = handed.ref();
                    if (!kept.containsKey(new Key(who.principal(), ref.digest()))) {
                        throw new LiteV1Api.MalformedRequest("the file " + ref.name() + " of " + dataset + " is not here: send"
                                + " it first (PUT " + LegendHttpServer.FILES + ref.digest() + "), once for each load of it");
                    }
                    wanted.put(ref.digest(), ref);
                }
            });
            for (String digest : wanted.keySet()) {
                Kept its = kept.remove(new Key(who.principal(), digest));
                if (its != null) {
                    taken.put(digest, its.file());
                }
            }
        }
        return new Taken(taken);
    }

    /** What one run took: gone when it is closed. */
    record Taken(Map<String, Path> files) implements AutoCloseable {

        DataStores stores() {
            return DataStores.files(files);
        }

        @Override
        public void close() {
            files.values().forEach(SentFiles::delete);
        }
    }

    private static void delete(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            LOG.log(System.Logger.Level.WARNING, "a file sent for a load could not be deleted, " + file + ": " + e);
        }
    }

    @Override
    public void close() {
        kept.values().forEach(each -> delete(each.file()));
        kept.clear();
    }
}
