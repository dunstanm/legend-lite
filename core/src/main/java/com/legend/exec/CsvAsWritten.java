// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.exec;

import com.legend.error.DataError;
import com.legend.executionplan.DataRef;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * A CSV FILE'S BYTES, UNCHANGED, refused at what one database's reader takes, without an error, for other rows than
 * another's. In a line at the file's top that is no row: a quote that does not open a value at its start and close it at
 * its end, where one reader ends the line, and so begins the rows, at another byte than another. In a file whose format
 * names an escape character: one written before a character that is neither the quote nor itself, which one reader keeps
 * and another drops, and a quote written twice inside a value, which each reads its own way. And, for a reader that is
 * {@code strict}: a line that is only {@code \.}, where it stops reading, a quote that neither opens nor closes a value,
 * which it drops, and with it the line's end where the next such quote is on a later line, and the character it is told
 * is the quote of a file that has none.
 */
final class CsvAsWritten extends FilterInputStream {

    /** Where a byte is: at a value's start, in a value written bare, in one in quotes, past an escape character in one,
     *  or past a quote in one, which closes it or is the first of two. */
    private enum In { START, BARE, QUOTES, ESCAPED, CLOSED }

    /** No byte: what stands for a character the format has not. */
    private static final int NONE = 256;

    private final String name;
    private final int delimiter;
    private final int quote;
    private final int escape;
    private final boolean strict;
    /** Whether the quote is one the file's format has not, and its reader is told. */
    private final boolean never;
    /** Whether a row is checked at all: a reader that is not strict reads every row as another does, but where the
     *  format names an escape character. */
    private final boolean rows;
    /** The lines at the file's top that are no rows, and are still to come. */
    private int top;
    private In in = In.START;
    private long line = 1;
    /** How much of {@code \.} this line is so far; -1 where it is something else. */
    private int end;

    private CsvAsWritten(String name, DataRef.Csv csv, InputStream bytes, boolean strict, int noQuote) {
        super(bytes);
        this.name = name;
        this.delimiter = csv.delimiter();
        this.quote = csv.quote() == null ? noQuote : csv.quote();
        this.escape = csv.escape() == null ? NONE : csv.escape();
        this.strict = strict;
        this.never = csv.quote() == null && noQuote != NONE;
        this.rows = strict || escape != NONE;
        this.top = csv.header();
    }

    /** {@code bytes}, the file {@code name}'s, refused where a line at its top or its escape character is read by one
     *  database otherwise than by another: as they are, where its format names no quote, or neither such a line nor an
     *  escape character. */
    static InputStream escapes(String name, DataRef.Csv csv, InputStream bytes) {
        return csv.quote() == null || csv.escape() == null && csv.header() == 0 ? bytes
                : new CsvAsWritten(name, csv, bytes, false, NONE);
    }

    /** {@code bytes}, the file {@code name}'s, for a strict reader, which is told that {@code noQuote} is the quote of a
     *  file that has none. */
    static InputStream strict(String name, DataRef.Csv csv, char noQuote, InputStream bytes) {
        return new CsvAsWritten(name, csv, bytes, true, noQuote);
    }

    @Override
    public int read() throws IOException {
        byte[] one = new byte[1];
        return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
    }

    @Override
    public int read(byte[] into, int from, int length) throws IOException {
        int read = super.read(into, from, length);
        for (int i = from; i < from + read && (rows || top > 0); i++) {
            pass(into[i]);
        }
        return read;
    }

    private void pass(byte b) {
        if (in == In.QUOTES) {
            if (b == quote) {
                in = In.CLOSED;
                end = -1;
            } else if (b == escape) {
                in = In.ESCAPED;
            } else if (b == '\n' && top > 0) {
                throw endsInQuotes();
            }
        } else if (in == In.ESCAPED) {
            if (top > 0 ? b == '\n' : b != quote && b != escape) {
                throw top > 0 ? endsInQuotes() : refused("has its escape character before a character that is neither a"
                        + " quote nor itself: one database keeps the escape character there, and another drops it");
            }
            in = In.QUOTES;
        } else if (b == quote) {
            quoteOutsideQuotes();
        } else if (b == '\n' || b == '\r') {
            if (strict && end == 2) {
                throw refused("is only \\., which would end the file there" + (never ? "" : ": it is written in quotes"));
            }
            in = In.START;
            end = 0;
        } else {
            if (in == In.CLOSED && (strict || top > 0) && b != delimiter) {
                throw refused("has text after a value's closing quote: the whole value is written in quotes, and a"
                        + " quote in it " + (escape == NONE ? "twice" : "after the escape character"));
            }
            in = b == delimiter ? In.START : In.BARE;
            end = end == 0 && b == '\\' ? 1 : end == 1 && b == '.' ? 2 : -1;
        }
        if (b == '\n') {
            line++;
            if (top > 0) {
                top--;
            }
        }
    }

    private DataError endsInQuotes() {
        return refused("is no row of the file, and ends inside quotes: one database ends such a line there, and another"
                + " where the quotes close");
    }

    /** A quote where no value in quotes is open: it opens one, or is the second of two, or is of a bare value's text. */
    private void quoteOutsideQuotes() {
        if (never) {
            throw refused("holds the character U+" + String.format(java.util.Locale.ROOT, "%04X", quote) + ", which its"
                    + " database's reader takes for a quote, in a file whose format names none");
        }
        if (in == In.BARE) {
            if (strict || top > 0) {
                throw refused("has a quote inside a value that is not in quotes: the value is written in quotes, and"
                        + " the quote " + (escape == NONE ? "twice" : "after the escape character"));
            }
        } else if (in == In.CLOSED && escape != NONE) {
            throw refused("has a quote written twice inside a value: where the format names an escape character, the"
                    + " quote is written after it");
        } else {
            in = In.QUOTES;
        }
        end = -1;
    }

    private DataError refused(String why) {
        return new DataError("the file '" + name + "': line " + line + " " + why);
    }
}
