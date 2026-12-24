// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.exec;

import com.legend.error.DataError;
import com.legend.executionplan.DataRef;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

/** What a CSV file's bytes are refused at as they pass, and that those that pass are the file's. */
class CsvAsWrittenTest {

    private static final DataRef.Csv ESCAPED = new DataRef.Csv(',', '"', '\\', 0);
    private static final DataRef.Csv BARE = new DataRef.Csv('|', null, null, 0);

    /** What reading {@code text} to its end says: nothing where it passes whole. */
    private static String read(DataRef.Csv csv, boolean strict, byte[] text) throws IOException {
        InputStream bytes = new ByteArrayInputStream(text);
        try (InputStream in = strict ? CsvAsWritten.strict("f.csv", csv, '\u0001', bytes) : CsvAsWritten.escapes("f.csv", csv,
                bytes)) {
            assertEquals(Arrays.toString(text), Arrays.toString(in.readAllBytes()));
            return "";
        } catch (DataError refused) {
            return String.valueOf(refused.getMessage());
        }
    }

    private static String read(DataRef.Csv csv, boolean strict, String text) throws IOException {
        return read(csv, strict, text.getBytes(StandardCharsets.UTF_8));
    }

    /** Where every reader reads a file alike there is nothing to refuse: one with no quote, and one with no escape
     *  character whose every line is a row. */
    @Test
    void aFileEveryReaderReadsAlikeIsReadAsItIs() {
        InputStream bytes = InputStream.nullInputStream();
        assertSame(bytes, CsvAsWritten.escapes("f.csv", new DataRef.Csv(',', '"', null, 0), bytes));
        assertSame(bytes, CsvAsWritten.escapes("f.csv", BARE, bytes));
        assertSame(bytes, CsvAsWritten.escapes("f.csv", new DataRef.Csv('|', null, null, 3), bytes));
    }

    /** A line at the top that is no row ends where its line does to one reader, and where its quotes close to another:
     *  it is written as a row is, and what else it holds is its own. The rows after it are checked as rows. */
    @Test
    void aLineThatIsNoRowEndsWhereEveryReaderEndsIt() throws IOException {
        DataRef.Csv two = new DataRef.Csv(',', '"', null, 2);
        DataRef.Csv escaped = new DataRef.Csv(',', '"', '\\', 1);
        for (boolean strict : new boolean[] {false, true}) {
            assertEquals("", read(two, strict, "\"made by\",\"a \"\"b\"\"\"\r\nany, width\n\"x\ny\",1\n"));
            assertEquals("", read(two, strict, "one line alone"));
            assertEquals("", read(escaped, strict, "\"C:\\temp\",\"a\\\"b\",c\\d\n\"x\\\\\",1\n"));
            assertEquals("the file 'f.csv': line 2 is no row of the file, and ends inside quotes: one database ends such a"
                    + " line there, and another where the quotes close", read(two, strict, "made by\n\"Report\nx,1\n"));
            assertEquals("the file 'f.csv': line 1 is no row of the file, and ends inside quotes: one database ends such a"
                    + " line there, and another where the quotes close", read(escaped, strict, "\"a\\\nx,1\n"));
            assertEquals("the file 'f.csv': line 1 has a quote inside a value that is not in quotes: the value is written in"
                    + " quotes, and the quote twice", read(two, strict, "Rep\"ort\nfor March\nx,1\n"));
            assertEquals("the file 'f.csv': line 2 has text after a value's closing quote: the whole value is written in"
                    + " quotes, and a quote in it twice", read(two, strict, "made by\n\"a\"b\"c\"\nx,1\n"));
            assertEquals("the file 'f.csv': line 1 has a quote written twice inside a value: where the format names an escape"
                    + " character, the quote is written after it", read(escaped, strict, "\"a\"\"b\"\nx,1\n"));
            assertEquals("the file 'f.csv': line 2 has its escape character before a character that is neither a quote nor"
                    + " itself: one database keeps the escape character there, and another drops it",
                    read(escaped, strict, "\"C:\\temp\"\n\"C:\\temp\",1\n"));
        }
        // past the lines that are no rows, a reader that is not strict reads a quote as every other does
        assertEquals("", read(two, false, "a\nb\nRep\"ort,\"c\" d\n"));
        assertEquals("the file 'f.csv': line 3 has a quote inside a value that is not in quotes: the value is written in"
                + " quotes, and the quote twice", read(two, true, "a\nb\nRep\"ort\n"));
        assertEquals("the file 'f.csv': line 1 holds the character U+0001, which its database's reader takes for a quote, in"
                + " a file whose format names none", read(new DataRef.Csv('|', null, null, 1), true, "made\u0001by\na|b\n"));
    }

    /** An escape character stands before a quote or itself, inside a value in quotes; outside one it is a character. */
    @Test
    void anEscapeCharacterIsReadAlikeOrRefused() throws IOException {
        for (boolean strict : new boolean[] {false, true}) {
            assertEquals("", read(ESCAPED, strict, "\"a\\\"b\",\"c\\\\\"\nd\\e,\\\n\"f\n\\\"g\",h\n"));
            assertEquals("the file 'f.csv': line 2 has its escape character before a character that is neither a quote nor"
                    + " itself: one database keeps the escape character there, and another drops it",
                    read(ESCAPED, strict, "a,b\n\"c\\nd\"\n"));
            assertEquals("the file 'f.csv': line 1 has a quote written twice inside a value: where the format names an escape"
                    + " character, the quote is written after it", read(ESCAPED, strict, "\"a\"\"b\"\n"));
        }
        // what one reader alone takes for other rows is that reader's to refuse
        assertEquals("", read(ESCAPED, false, "a\"b,\"c\" d\n\\.\n"));
        assertEquals("the file 'f.csv': line 1 has a quote inside a value that is not in quotes: the value is written in"
                + " quotes, and the quote after the escape character", read(ESCAPED, true, "a\"b\n"));
        assertEquals("the file 'f.csv': line 1 has text after a value's closing quote: the whole value is written in quotes,"
                + " and a quote in it after the escape character", read(ESCAPED, true, "\"c\" d\n"));
    }

    /** A strict reader of a file with no quote is told a character for one: the file holds none of it, and any other byte
     *  is the file's. */
    @Test
    void aFileWithNoQuoteHoldsNoneToAStrictReader() throws IOException {
        assertEquals("", read(BARE, true, "\"a|b\"c\n\"|\n"));
        assertEquals("", read(BARE, true, new byte[] {'a', (byte) 0xff, '|', (byte) 0xc3, (byte) 0xa9, '\n'}));
        assertEquals("the file 'f.csv': line 2 holds the character U+0001, which its database's reader takes for a quote, in"
                + " a file whose format names none", read(BARE, true, "a|b\nc|\u0001\n"));
        assertEquals("the file 'f.csv': line 2 is only \\., which would end the file there", read(BARE, true, "a|b\n\\.\n"));
        // the character that parts a file's values is its own: the reader is told another
        assertEquals("", readTold(new DataRef.Csv('\u0001', null, null, 0), '\u0002', "a\u0001b\n"));
        assertEquals("the file 'f.csv': line 1 holds the character U+0002, which its database's reader takes for a quote, in"
                + " a file whose format names none", readTold(new DataRef.Csv('\u0001', null, null, 0), '\u0002',
                        "a\u0001\u0002\n"));
    }

    private static String readTold(DataRef.Csv csv, char noQuote, String text) throws IOException {
        try (InputStream in = CsvAsWritten.strict("f.csv", csv, noQuote, new ByteArrayInputStream(text.getBytes(
                StandardCharsets.UTF_8)))) {
            in.readAllBytes();
            return "";
        } catch (DataError refused) {
            return String.valueOf(refused.getMessage());
        }
    }
}
