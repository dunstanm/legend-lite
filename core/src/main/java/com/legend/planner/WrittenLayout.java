// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.planner;

import com.legend.base.Nullable;
import com.legend.json.Json;
import com.legend.model.ConnectionDefinition;
import com.legend.model.IngestDefinition;
import com.legend.protocol.Protocol;
import com.legend.sql.dialect.BatchLanding;

/**
 * HOW AN INGEST'S CSV FILES ARE LAID OUT, as its format says it ({@code fieldDelimiter}, {@code recordDelimiter},
 * {@code headerRowsToSkipCount}, {@code parseHeader}, {@code quoteCharacter}, {@code escapeCharacter} and
 * {@code replaceInvalidCharacters}). A format that says none of them is laid out as lite's files always were: a comma
 * between values, a double quote around one, and a first line of the columns' names. One that says any takes, for each it
 * leaves out, the default of legend-studio's own model of the format: a comma, lines that end in a new line, no line at
 * the top that is no row, no header read, no quote and no escape. What lite cannot follow is refused by name.
 */
final class WrittenLayout {

    /** A file whose format says nothing of its layout. */
    static final BatchLanding.Layout UNSAID = new BatchLanding.Layout(',', '"', null, 1, true);

    private WrittenLayout() {
    }

    private static Protocol.PIngestLayout layout(IngestDefinition ingest) {
        Protocol.PIngestReadMode read = ingest.ingest().readMode();
        return read == null || read.format() == null ? Protocol.PIngestLayout.UNSAID : read.format().layout();
    }

    /** Whether {@code ingest}'s format says anything of its files' layout. */
    static boolean said(IngestDefinition ingest) {
        return !layout(ingest).equals(Protocol.PIngestLayout.UNSAID);
    }

    /** How the files of {@code ingest} are laid out. */
    static BatchLanding.Layout of(IngestDefinition ingest) {
        Protocol.PIngestLayout said = layout(ingest);
        if (said.equals(Protocol.PIngestLayout.UNSAID)) {
            return UNSAID;
        }
        char delimiter = said.fieldDelimiter() == null ? ',' : character("fieldDelimiter", said.fieldDelimiter());
        Character quote = said.quoteCharacter() == null ? null : (Character) character("quoteCharacter",
                said.quoteCharacter());
        Character escape = said.escapeCharacter() == null ? null : (Character) character("escapeCharacter",
                said.escapeCharacter());
        if (quote != null && quote == delimiter || escape != null && escape == delimiter) {
            throw new IllegalArgumentException("its fieldDelimiter " + shown(String.valueOf(delimiter)) + " is its"
                    + " quoteCharacter or its escapeCharacter too: a value would end where its quote begins");
        }
        if (escape != null && quote == null) {
            throw new IllegalArgumentException("its escapeCharacter " + shown(String.valueOf(escape)) + " stands before a"
                    + " quote inside a value in quotes, and it names no quoteCharacter");
        }
        if (said.recordDelimiter() != null && !said.recordDelimiter().equals("\n")) {
            throw new IllegalArgumentException("its recordDelimiter " + shown(said.recordDelimiter()) + ": lite reads"
                    + " lines that end in a new line ('\\n'), each database taking a carriage return before it as part of the"
                    + " line's end");
        }
        if (Boolean.TRUE.equals(said.replaceInvalidCharacters())) {
            throw new IllegalArgumentException("its replaceInvalidCharacters=true: a file with bytes that are no UTF-8 text"
                    + " is refused, and none of them is replaced");
        }
        long lines = said.headerRowsToSkipCount() == null ? 0 : said.headerRowsToSkipCount();
        if (Boolean.TRUE.equals(said.parseHeader())) {
            if (lines > 1) {
                throw new IllegalArgumentException("its parseHeader=true with headerRowsToSkipCount=" + lines
                        + ": which of those lines names the columns is not public (0 or 1: the first line does)");
            }
            return new BatchLanding.Layout(delimiter, quote, sameAs(escape, quote), 1, true);
        }
        if (lines > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("its headerRowsToSkipCount=" + lines + " is more lines than a file has");
        }
        return new BatchLanding.Layout(delimiter, quote, sameAs(escape, quote), (int) lines, false);
    }

    /** {@code escape}, or null where it is the quote itself: a quote written twice. */
    private static @Nullable Character sameAs(@Nullable Character escape, @Nullable Character quote) {
        return escape == null || escape.equals(quote) ? null : escape;
    }

    /** Refuses what {@code ingest}'s format says of its files' layout where lite cannot follow it, or a history target of
     *  {@code type} cannot. */
    static void check(IngestDefinition ingest, ConnectionDefinition.DatabaseType type) {
        BatchLanding.Layout layout = of(ingest);
        int most = HistoryPlanner.landingOn(type).mostHeaderLines();
        if (layout.header() > most) {
            throw new IllegalArgumentException("its headerRowsToSkipCount=" + layout.header() + ": a " + type
                    + " database's own reader leaves out " + most + " at most");
        }
    }

    /** The one character {@code value}, which {@code setting} says: a byte to every database, so ASCII's, and no line's
     *  end. */
    private static char character(String setting, String value) {
        if (value.length() != 1 || value.charAt(0) > 127 || value.charAt(0) == 0 || value.charAt(0) == '\n'
                || value.charAt(0) == '\r') {
            throw new IllegalArgumentException("its " + setting + " " + shown(value) + " is not one ASCII character, a"
                    + " line's end aside: Postgres and Snowflake read it as one byte");
        }
        return value.charAt(0);
    }

    /** {@code value} as a model's reader would see it written, its characters that do not print among them. */
    private static String shown(String value) {
        return Json.toCompact(value);
    }
}
