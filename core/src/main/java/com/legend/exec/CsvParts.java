// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.exec;

import com.legend.executionplan.DataRef;

import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** A CSV file cut between its records, for a database that reads many files at once but each on one processor. Every part
 *  after the first begins with a copy of the file's header: the lines at its top that are no rows, each ended where its
 *  line is, as the database counts them. Closed, it ends the reading of all of them. */
final class CsvParts implements AutoCloseable {

    /** The file's bytes from {@code from} to {@code to}: the part's line {@code n} is the file's {@code after + n}. */
    record Part(long from, long to, long after) {
    }

    private final Path file;
    private final byte[] header;
    private final List<Part> all;
    private volatile boolean closed;

    private CsvParts(Path file, byte[] header, List<Part> all) {
        this.file = file;
        this.header = header;
        this.all = List.copyOf(all);
    }

    /** No byte: what stands for a character the format has not. */
    private static final int NONE = 256;

    /** {@code file} in parts of at least {@code size} bytes, the last apart. In UTF-8 no byte of a longer character is an
     *  ASCII one: a file whose delimiter, quote or escape is not is one part. */
    static CsvParts of(Path file, DataRef.Csv csv, long size) throws IOException {
        long length = Files.size(file);
        int delimiter = csv.delimiter();
        int quote = csv.quote() == null ? NONE : csv.quote();
        int escape = csv.escape() == null ? NONE : csv.escape();
        if (length <= size || delimiter > 127 || quote != NONE && quote > 127 || escape != NONE && escape > 127) {
            return new CsvParts(file, new byte[0], List.of(new Part(0, length, 0)));
        }
        List<Part> all = new ArrayList<>();
        long at = 0;
        long lines = 0;
        long header = 0;
        long headerLines = 0;
        int top = csv.header();
        Part next = new Part(0, length, 0);
        boolean quoted = false;
        boolean escaped = false;
        boolean plain = false;   // a quote in a cell that did not begin with one is of its text
        byte[] read = new byte[1 << 16];
        try (InputStream in = Files.newInputStream(file)) {
            for (int n = in.read(read); n > 0; n = in.read(read)) {
                for (int i = 0; i < n; i++) {
                    byte b = read[i];
                    at++;
                    if (b == '\n') {
                        lines++;
                    }
                    if (headerLines < top) {
                        if (b == '\n') {
                            headerLines++;
                            header = at;
                        }
                    } else if (escaped) {
                        escaped = false;
                    } else if (quoted) {
                        escaped = b == escape;
                        quoted = b != quote;   // one doubled closes the cell and opens it again
                    } else if (b == quote) {
                        quoted = !plain;
                    } else if (b != '\n') {
                        plain = b != delimiter;
                    } else {
                        plain = false;
                        if (at - next.from() >= size && at < length) {
                            all.add(new Part(next.from(), at, next.after()));
                            next = new Part(at, length, lines - headerLines);
                        }
                    }
                }
            }
        }
        all.add(next);
        try (InputStream in = Files.newInputStream(file)) {
            return new CsvParts(file, all.size() == 1 ? new byte[0] : in.readNBytes(Math.toIntExact(header)), all);
        }
    }

    List<Part> all() {
        return all;
    }

    /** {@code part} as a file of its own. */
    InputStream open(Part part) throws IOException {
        InputStream rows = Files.newInputStream(file);
        rows.skipNBytes(part.from());
        return new SequenceInputStream(new ByteArrayInputStream(part.from() == 0 ? new byte[0] : header),
                new FilterInputStream(rows) {
                    private long left = part.to() - part.from();

                    @Override
                    public int read() throws IOException {
                        byte[] one = new byte[1];
                        return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
                    }

                    @Override
                    public int read(byte[] into, int from, int most) throws IOException {
                        if (closed) {
                            throw new IOException("the sending of the file was stopped");
                        }
                        int n = left == 0 ? -1 : in.read(into, from, (int) Math.min(most, left));
                        left -= Math.max(n, 0);
                        return n;
                    }
                });
    }

    @Override
    public void close() {
        closed = true;
    }
}
