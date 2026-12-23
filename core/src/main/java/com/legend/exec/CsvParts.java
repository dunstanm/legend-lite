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
 *  after the first begins with a copy of the file's first record, its header. Closed, it ends the reading of all of them. */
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

    /** {@code file} in parts of at least {@code size} bytes, the last apart. In UTF-8 no byte of a longer character is an
     *  ASCII one: a file whose delimiter or quote is not is one part. */
    static CsvParts of(Path file, DataRef.Csv csv, long size) throws IOException {
        long length = Files.size(file);
        if (length <= size || csv.delimiter() > 127 || csv.quote() > 127) {
            return new CsvParts(file, new byte[0], List.of(new Part(0, length, 0)));
        }
        List<Part> all = new ArrayList<>();
        long at = 0;
        long lines = 0;
        long header = 0;
        long headerLines = 0;
        Part next = new Part(0, length, 0);
        boolean quoted = false;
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
                    if (quoted) {
                        quoted = b != csv.quote();   // one doubled closes the cell and opens it again
                    } else if (b == csv.quote()) {
                        quoted = !plain;
                    } else if (b != '\n') {
                        plain = b != csv.delimiter();
                    } else {
                        plain = false;
                        if (header == 0) {
                            header = at;
                            headerLines = lines;
                        } else if (at - next.from() >= size && at < length) {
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
