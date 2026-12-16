// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.result;

import com.legend.executionplan.ExecutionPlan;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Rows of a typed result, held column by column (docs/RESULT_BOUNDARY_PROGRAM_2026_10_26.md R8 and §8 item 4, ruled
 * 2026-10-26): one typed array per plan column with a null mask, behind ONE accessor, so no writer knows the
 * representation. A column of Pure type {@code Integer} is held as {@code long}s, {@code Float} as {@code double}s,
 * {@code Boolean} as {@code boolean}s, every other kind as the cell the session decoded (an exact {@code BigDecimal},
 * a date literal, a text, a structure's map or list); an Integer past 63 bits is held exactly beside the {@code long}s.
 * A reader that knows a column's kind lays it out in Arrow's own buffers instead (the serving path's phase 5,
 * 2026-12-15: a text column's UTF-8 bytes, a decimal's unscaled integers at the column's scale, a timestamp's counts
 * of the column's own unit), a cell the buffer does not hold exactly held beside it as its carrier. Either way
 * {@link #get} answers the session's carrier of the cell ({@code exec.Statements#batches}): nothing here converts a
 * value.
 * A tagged column's cell arrives as a {@link TaggedCell}, the slot index beside the slot's carrier (track F,
 * 2026-10-29): {@link #get} is the carrier, {@link #tag} the slot.
 *
 * <p>A batch is immutable once built ({@link Builder#build}).
 */
public final class Batch {

    private final List<ExecutionPlan.Column> columns;
    private final Vector[] vectors;
    private final int size;

    private Batch(List<ExecutionPlan.Column> columns, Vector[] vectors, int size) {
        this.columns = columns;
        this.vectors = vectors;
        this.size = size;
    }

    /** The columns, with their three type facts. */
    public List<ExecutionPlan.Column> columns() {
        return columns;
    }

    /** The unit a timestamp in each column is held in, in column order: the column's own where its reader filled it
     *  typed (ruling D20 of the serving path), a nanosecond where its cells are carriers (a carrier holds nine
     *  digits). A column of no timestamp says a nanosecond too, and nobody reads it. */
    public List<Unit> units() {
        List<Unit> out = new ArrayList<>(vectors.length);
        for (Vector v : vectors) {
            out.add(v instanceof Timestamps stamps ? stamps.unit : Unit.NANOSECOND);
        }
        return List.copyOf(out);
    }

    /** {@link #units} of an answer of {@code width} columns held as carriers: a nanosecond each. */
    public static List<Unit> carried(int width) {
        return Collections.nCopies(width, Unit.NANOSECOND);
    }

    /** These rows as a batch of {@code placed}: this batch's i-th column held at {@code place[i]}, its buffer the
     *  same one (no cell copied). For a reader whose statement answers its columns in another order, or under other
     *  names, than its answer's (a keyed plan's body). */
    public Batch placed(List<ExecutionPlan.Column> placed, int[] place) {
        if (placed.size() != vectors.length || place.length != vectors.length) {
            throw new IllegalArgumentException("a batch of " + vectors.length + " columns placed as " + placed.size()
                    + " by " + place.length + " places");
        }
        Vector[] moved = new Vector[vectors.length];
        for (int i = 0; i < vectors.length; i++) {
            moved[place[i]] = vectors[i];
        }
        return new Batch(List.copyOf(placed), moved, size);
    }

    /** How many rows. */
    public int size() {
        return size;
    }

    /** How many columns. */
    public int width() {
        return vectors.length;
    }

    /** Whether row {@code row}'s cell of column {@code column} is null. */
    public boolean isNull(int row, int column) {
        check(row);
        return vectors[column].isNull(row);
    }

    /** Row {@code row}'s cell of column {@code column}: the session's carrier, or null. */
    public @com.legend.base.Nullable Object get(int row, int column) {
        check(row);
        return vectors[column].get(row);
    }

    /** Row {@code row}'s tag of tagged column {@code column}: the slot index its cell is in ({@link TaggedCell}), or
     *  -1 for a null cell; refused by name on a column that carries no tag. */
    public int tag(int row, int column) {
        check(row);
        return vectors[column].tag(row, columns.get(column));
    }

    /** Row {@code row}'s cells, in column order (a collector's and a test's convenience). */
    public List<Object> row(int row) {
        check(row);
        List<Object> out = new ArrayList<>(vectors.length);
        for (Vector v : vectors) {
            out.add(v.get(row));
        }
        return Collections.unmodifiableList(out);
    }

    private void check(int row) {
        if (row < 0 || row >= size) {
            throw new IndexOutOfBoundsException("row " + row + " of a batch of " + size);
        }
    }

    /** A batch of {@code columns} being filled, up to {@code capacity} rows. */
    public static Builder builder(List<ExecutionPlan.Column> columns, int capacity) {
        return new Builder(columns, capacity);
    }

    /** Rows a caller holds as their carriers (a host's rows, a constant's, a test's side: never a database's read,
     *  which fills its batches as it reads), as batches of up to {@code capacity} rows, in order; none for no row. */
    public static List<Batch> of(List<ExecutionPlan.Column> columns, Iterable<? extends List<?>> rows, int capacity) {
        List<Batch> out = new ArrayList<>();
        Builder filling = null;
        for (List<?> row : rows) {
            if (filling == null) {
                filling = builder(columns, capacity);
            }
            filling.add(row);
            if (filling.full()) {
                out.add(filling.build());
                filling = null;
            }
        }
        if (filling != null) {
            out.add(filling.build());
        }
        return out;
    }

    /** Fills a batch row by row; {@link #build} hands it over and the builder is spent. */
    public static final class Builder {
        private final List<ExecutionPlan.Column> columns;
        private final Vector[] vectors;
        private final int capacity;
        private int size;
        private boolean built;

        private Builder(List<ExecutionPlan.Column> columns, int capacity) {
            if (capacity < 1) {
                throw new IllegalArgumentException("a batch holds at least one row: capacity " + capacity);
            }
            this.columns = List.copyOf(columns);
            this.capacity = capacity;
            this.vectors = new Vector[this.columns.size()];
            for (int i = 0; i < vectors.length; i++) {
                vectors[i] = Vector.of(this.columns.get(i), capacity);
            }
        }

        /** Adds one row, its cells in column order. */
        public void add(List<?> cells) {
            if (built) {
                throw new IllegalStateException("a built batch takes no more rows");
            }
            if (cells.size() != vectors.length) {
                throw new IllegalArgumentException("a row of " + cells.size() + " cells for " + vectors.length
                        + " columns " + columns.stream().map(ExecutionPlan.Column::name).toList());
            }
            if (size == capacity) {
                throw new IllegalStateException("the batch is full: " + capacity + " rows");
            }
            for (int i = 0; i < vectors.length; i++) {
                vectors[i].set(size, cells.get(i), columns.get(i));
            }
            size++;
        }

        // ---- the typed fill (the serving path's phase 5.1 spike, 2026-12-15): a session that reads a driver's
        // typed getters writes each cell of the row in progress straight into its column's buffer -- no object a
        // cell, no list a row -- then ends the row. A column's layout is chosen before the first row.

        /** Column {@code column} held as Arrow's utf8: offsets and UTF-8 bytes. */
        public void asUtf8(int column) {
            layout(column, new Utf8(capacity));
        }

        /** Column {@code column} held as Arrow's timestamp of {@code unit}: a count of units since the epoch. */
        public void asTimestamps(int column, Unit unit) {
            layout(column, new Timestamps(capacity, unit));
        }

        /** Column {@code column} held as Arrow's decimal128 at {@code scale}. */
        public void asDecimals(int column, int scale) {
            layout(column, new Decimals(capacity, scale));
        }

        private void layout(int column, Vector v) {
            if (size != 0 || built) {
                throw new IllegalStateException("a column's layout is chosen before the batch's first row");
            }
            vectors[column] = v;
        }

        public void setNull(int column) {
            vectors[column].setNull(size);
        }

        public void setLong(int column, long value) {
            ((Longs) vectors[column]).put(size, value);
        }

        public void setDouble(int column, double value) {
            ((Doubles) vectors[column]).put(size, value);
        }

        public void setBoolean(int column, boolean value) {
            ((Booleans) vectors[column]).put(size, value);
        }

        public void setText(int column, String value) {
            ((Utf8) vectors[column]).put(size, value);
        }

        /** A timestamp cell: {@code seconds} since the epoch and {@code nanos} of the second, held in the column's
         *  unit; false, and nothing held, when the unit cannot hold it exactly (the caller hands the carrier). */
        public boolean setTimestamp(int column, long seconds, int nanos) {
            return ((Timestamps) vectors[column]).put(size, seconds, nanos);
        }

        /** A decimal cell at the column's scale whose unscaled value is {@code unscaled}. */
        public void setDecimal(int column, long unscaled) {
            ((Decimals) vectors[column]).put(size, unscaled);
        }

        /** The scale column {@code column}'s decimals are held at. */
        public int decimalScale(int column) {
            return ((Decimals) vectors[column]).scale;
        }

        /** Any cell as its carrier (what {@link #add} hands a column). */
        public void setCell(int column, @com.legend.base.Nullable Object cell) {
            vectors[column].set(size, cell, columns.get(column));
        }

        /** The row in progress is whole. */
        public void endRow() {
            if (built) {
                throw new IllegalStateException("a built batch takes no more rows");
            }
            if (size == capacity) {
                throw new IllegalStateException("the batch is full: " + capacity + " rows");
            }
            size++;
        }

        // ---- the columnar fill (the serving path's phase 6, 2026-12-15): a session that holds its rows a column at
        // a time (DuckDB's chunk, read through its C library) writes each column's buffers whole, for rows from the
        // first of a builder no row was added to, then says how many rows they are ({@link #filled}). A cell the
        // buffers do not hold (a carrier; a value past its buffer's width) is put at its row ({@link #setCellAt}).

        /** Column {@code column}'s values' buffer, the caller's to write from its first row: eight little-endian
         *  bytes a cell of an Integer, a Float or a timestamp column, sixteen of a decimal's. */
        public byte[] values(int column) {
            return switch (vectors[column]) {
                case Longs v -> v.values;
                case Doubles v -> v.values;
                case Timestamps v -> v.values;
                case Decimals v -> v.values;
                default -> throw new IllegalStateException("column '" + columns.get(column).name()
                        + "' holds its cells in no buffer of fixed width");
            };
        }

        /** A Boolean column's bits, the caller's to write from its first row (a bit a cell, all clear). */
        public byte[] bits(int column) {
            return ((Booleans) vectors[column]).bits;
        }

        /** Column {@code column}'s validity bitmap for a column of {@code nulls} null cells (one or more), every bit
         *  set: the caller clears each null cell's. */
        public byte[] validity(int column, int nulls) {
            Vector v = vectors[column];
            if (nulls < 1 || v.validity != null) {
                throw new IllegalStateException("a column's validity is written once, for a column that has a null");
            }
            byte[] bits = new byte[(capacity + 7) >>> 3];
            Arrays.fill(bits, (byte) 0xFF);
            v.validity = bits;
            v.nullCount = nulls;
            return bits;
        }

        /** A text column's ends, the caller's to write: {@code capacity + 1} little-endian int32s, the first 0, cell
         *  {@code i}'s bytes ending at the {@code i + 1}-th (a null cell's where the cell before it ends). */
        public byte[] offsets(int column) {
            return ((Utf8) vectors[column]).offsets;
        }

        /** A text column's bytes, the caller's to write: a buffer of at least {@code bytes}, every one of which the
         *  column's cells use. */
        public byte[] text(int column, int bytes) {
            Utf8 v = (Utf8) vectors[column];
            if (v.data.length < bytes) {
                v.data = new byte[bytes];
            }
            v.used = bytes;
            return v.data;
        }

        /** Row {@code row}'s cell of column {@code column} as its carrier ({@link #setCell}'s, at a row the caller
         *  names): a null cell of a column whose validity the caller did not write, or a cell its buffer does not
         *  hold. */
        public void setCellAt(int column, int row, @com.legend.base.Nullable Object cell) {
            vectors[column].set(row, cell, columns.get(column));
        }

        /** The columns hold {@code rows} rows, written whole: the batch's size. */
        public void filled(int rows) {
            if (built || size != 0 || rows < 0 || rows > capacity) {
                throw new IllegalStateException("columns written whole hold the batch's rows from its first, up to its"
                        + " capacity " + capacity + ": " + rows + " rows after " + size);
            }
            size = rows;
        }

        public int size() {
            return size;
        }

        public boolean full() {
            return size == capacity;
        }

        public Batch build() {
            if (built) {
                throw new IllegalStateException("a batch is built once");
            }
            built = true;
            return new Batch(columns, vectors, size);
        }
    }

    /** A timestamp column's unit, as its database answers it. */
    public enum Unit {
        SECOND(1L, 1_000_000_000), MILLISECOND(1_000L, 1_000_000), MICROSECOND(1_000_000L, 1_000), NANOSECOND(1_000_000_000L, 1);

        final long perSecond;
        final int nanosEach;

        Unit(long perSecond, int nanosEach) {
            this.perSecond = perSecond;
            this.nanosEach = nanosEach;
        }
    }

    /** Column {@code column}'s vector, for a writer of this package that reads a whole column. */
    Vector vector(int column) {
        return vectors[column];
    }

    // (plain shifts, not a VarHandle's byte view: the browser's planner compiles this package too, and TeaVM has no
    // VarHandle -- the spike's first CI round, 2026-12-15)
    static long longAt(byte[] a, int at) {
        return (a[at] & 0xFFL) | (a[at + 1] & 0xFFL) << 8 | (a[at + 2] & 0xFFL) << 16 | (a[at + 3] & 0xFFL) << 24
                | (a[at + 4] & 0xFFL) << 32 | (a[at + 5] & 0xFFL) << 40 | (a[at + 6] & 0xFFL) << 48
                | (a[at + 7] & 0xFFL) << 56;
    }

    static void longAt(byte[] a, int at, long v) {
        a[at] = (byte) v;
        a[at + 1] = (byte) (v >>> 8);
        a[at + 2] = (byte) (v >>> 16);
        a[at + 3] = (byte) (v >>> 24);
        a[at + 4] = (byte) (v >>> 32);
        a[at + 5] = (byte) (v >>> 40);
        a[at + 6] = (byte) (v >>> 48);
        a[at + 7] = (byte) (v >>> 56);
    }

    private static int intAt(byte[] a, int at) {
        return (a[at] & 0xFF) | (a[at + 1] & 0xFF) << 8 | (a[at + 2] & 0xFF) << 16 | (a[at + 3] & 0xFF) << 24;
    }

    private static void intAt(byte[] a, int at, int v) {
        a[at] = (byte) v;
        a[at + 1] = (byte) (v >>> 8);
        a[at + 2] = (byte) (v >>> 16);
        a[at + 3] = (byte) (v >>> 24);
    }

    /** One column's cells in Arrow's layout: its values' buffers, and a validity bitmap (a bit set: present) made at
     *  the column's first null -- none while every cell is present, as Arrow writes a column of no null. */
    abstract static sealed class Vector permits Longs, Doubles, Booleans, Utf8, Timestamps, Decimals, Cells,
            TaggedCells {
        final int capacity;
        byte @com.legend.base.Nullable [] validity;
        int nullCount;

        Vector(int capacity) {
            this.capacity = capacity;
        }

        static Vector of(ExecutionPlan.Column c, int capacity) {
            if (RowDecode.slotWord(c.slot()).equals("TAGGED")) {
                // a tagged column: the carrier and the tag apart (TaggedCell; track F, 2026-10-29)
                return new TaggedCells(capacity);
            }
            if (c.multiplicity().upper() == null || c.multiplicity().upper() > 1) {
                // a many-valued column (an ARRAY slot): each cell a list of its element type's carriers (track A,
                // 2026-10-29: the Arrow writer's gate holds one; an Integer[*] column refused its lists here)
                return new Cells(capacity);
            }
            return switch (c.type()) {
                case "Integer" -> new Longs(capacity);
                case "Float" -> new Doubles(capacity);
                case "Boolean" -> new Booleans(capacity);
                default -> new Cells(capacity);
            };
        }

        final boolean isNull(int row) {
            byte[] v = validity;
            return v != null && (v[row >>> 3] & (1 << (row & 7))) == 0;
        }

        final void setNull(int row) {
            byte[] v = validity;
            if (v == null) {
                v = new byte[(capacity + 7) >>> 3];
                java.util.Arrays.fill(v, (byte) 0xFF);
                validity = v;
            }
            v[row >>> 3] &= (byte) ~(1 << (row & 7));
            nullCount++;
            nulled(row);
        }

        /** What a layout does for a null cell beside its validity bit. */
        void nulled(int row) {
        }

        /** Whether every cell is in the column's buffers: none held beside them as its carrier. */
        boolean plain() {
            return true;
        }

        abstract @com.legend.base.Nullable Object get(int row);

        abstract void set(int row, @com.legend.base.Nullable Object cell, ExecutionPlan.Column c);

        int tag(int row, ExecutionPlan.Column c) {
            throw new IllegalStateException("column '" + c.name() + "' (" + c.type() + ", slot " + c.slot()
                    + ") carries no tag: it is no tagged column");
        }

        static IllegalArgumentException refused(@com.legend.base.Nullable Object cell, ExecutionPlan.Column c) {
            return new IllegalArgumentException("column '" + c.name() + "' (" + c.type() + ", slot " + c.slot()
                    + "): a cell " + (cell == null ? "null" : cell.getClass().getSimpleName() + " " + cell)
                    + " is not its type's carrier");
        }
    }

    /** An Integer column, Arrow's int64: eight little-endian bytes a cell, and the exact value of a cell past 63 bits
     *  beside them; a text the database holds under an Integer column (the session's rule: {@code JdbcDecode}) is
     *  carried as the text. */
    static final class Longs extends Vector {
        final byte[] values;
        private Object @com.legend.base.Nullable [] other;

        Longs(int capacity) {
            super(capacity);
            values = new byte[capacity << 3];
        }

        void put(int row, long value) {
            longAt(values, row << 3, value);
        }

        @Override
        boolean plain() {
            return other == null;
        }

        @Override
        @com.legend.base.Nullable Object get(int row) {
            if (isNull(row)) {
                return null;
            }
            return other != null && other[row] != null ? other[row] : (Object) longAt(values, row << 3);
        }

        @Override
        void set(int row, @com.legend.base.Nullable Object cell, ExecutionPlan.Column c) {
            switch (cell) {
                case null -> setNull(row);
                case Long l -> put(row, l);
                case BigInteger b -> held(row, b);
                case String s -> held(row, s);
                default -> throw refused(cell, c);
            }
        }

        private void held(int row, Object cell) {
            if (other == null) {
                other = new Object[capacity];
            }
            other[row] = cell;
        }
    }

    /** A Float column, Arrow's float64: bit for bit; a text or an integer the database holds under a Float column
     *  (the session's rule, {@code JdbcDecode}: a Float property over a store's INTEGER column is the integer the
     *  database holds) carried as it is, beside the buffer. */
    static final class Doubles extends Vector {
        final byte[] values;
        private Object @com.legend.base.Nullable [] other;

        Doubles(int capacity) {
            super(capacity);
            values = new byte[capacity << 3];
        }

        void put(int row, double value) {
            longAt(values, row << 3, Double.doubleToRawLongBits(value));
        }

        @Override
        boolean plain() {
            return other == null;
        }

        @Override
        @com.legend.base.Nullable Object get(int row) {
            if (isNull(row)) {
                return null;
            }
            return other != null && other[row] != null ? other[row] : (Object) Double.longBitsToDouble(longAt(values, row << 3));
        }

        @Override
        void set(int row, @com.legend.base.Nullable Object cell, ExecutionPlan.Column c) {
            switch (cell) {
                case null -> setNull(row);
                case Double d -> put(row, d);
                case String s -> held(row, s);
                case Long l -> held(row, l);
                default -> throw refused(cell, c);
            }
        }

        private void held(int row, Object cell) {
            if (other == null) {
                other = new Object[capacity];
            }
            other[row] = cell;
        }
    }

    /** A Boolean column, Arrow's bool: a bit a cell. */
    static final class Booleans extends Vector {
        final byte[] bits;

        Booleans(int capacity) {
            super(capacity);
            bits = new byte[(capacity + 7) >>> 3];
        }

        void put(int row, boolean value) {
            if (value) {
                bits[row >>> 3] |= (byte) (1 << (row & 7));
            }
        }

        @Override
        @com.legend.base.Nullable Object get(int row) {
            return isNull(row) ? null : (Object) ((bits[row >>> 3] & (1 << (row & 7))) != 0);
        }

        @Override
        void set(int row, @com.legend.base.Nullable Object cell, ExecutionPlan.Column c) {
            switch (cell) {
                case null -> setNull(row);
                case Boolean b -> put(row, b);
                default -> throw refused(cell, c);
            }
        }
    }

    /** A text column, Arrow's utf8: each cell's UTF-8 bytes one after the other, and where each ends. */
    static final class Utf8 extends Vector {
        /** {@code capacity + 1} little-endian int32s: cell {@code i} is {@code data[offsets[i], offsets[i + 1])}. */
        final byte[] offsets;
        byte[] data;
        int used;
        /** A text UTF-8 does not hold (one with a lone surrogate), as the String it is, beside its bytes. */
        private Object @com.legend.base.Nullable [] other;

        Utf8(int capacity) {
            super(capacity);
            offsets = new byte[(capacity + 1) << 2];
            data = new byte[capacity << 4];
        }

        void put(int row, String s) {
            int n = s.length();
            if (data.length - used < n * 3) {
                data = java.util.Arrays.copyOf(data, Math.max(data.length << 1, used + n * 3));
            }
            byte[] d = data;
            int at = used;
            for (int i = 0; i < n; i++) {
                char ch = s.charAt(i);
                if (ch < 0x80) {
                    d[at++] = (byte) ch;
                } else if (ch < 0x800) {
                    d[at++] = (byte) (0xC0 | ch >> 6);
                    d[at++] = (byte) (0x80 | ch & 0x3F);
                } else if (Character.isHighSurrogate(ch) && i + 1 < n && Character.isLowSurrogate(s.charAt(i + 1))) {
                    int cp = Character.toCodePoint(ch, s.charAt(++i));
                    d[at++] = (byte) (0xF0 | cp >> 18);
                    d[at++] = (byte) (0x80 | cp >> 12 & 0x3F);
                    d[at++] = (byte) (0x80 | cp >> 6 & 0x3F);
                    d[at++] = (byte) (0x80 | cp & 0x3F);
                } else if (Character.isSurrogate(ch)) {
                    // a lone surrogate, as String.getBytes(UTF_8) writes one; the cell stays the String it is
                    // (the audit of 2026-12-15: the bytes alone answered a '?' where the carrier had kept it)
                    d[at++] = '?';
                    if (other == null) {
                        other = new Object[capacity];
                    }
                    other[row] = s;
                } else {
                    d[at++] = (byte) (0xE0 | ch >> 12);
                    d[at++] = (byte) (0x80 | ch >> 6 & 0x3F);
                    d[at++] = (byte) (0x80 | ch & 0x3F);
                }
            }
            used = at;
            intAt(offsets, (row + 1) << 2, at);
        }

        @Override
        void nulled(int row) {
            intAt(offsets, (row + 1) << 2, used);   // a null cell spans nothing
        }

        @Override
        @com.legend.base.Nullable Object get(int row) {
            if (isNull(row)) {
                return null;
            }
            if (other != null && other[row] != null) {
                return other[row];
            }
            int from = intAt(offsets, row << 2);
            return new String(data, from, intAt(offsets, (row + 1) << 2) - from,
                    java.nio.charset.StandardCharsets.UTF_8);
        }

        @Override
        boolean plain() {
            return other == null;
        }

        @Override
        void set(int row, @com.legend.base.Nullable Object cell, ExecutionPlan.Column c) {
            switch (cell) {
                case null -> setNull(row);
                case String s -> put(row, s);
                default -> throw refused(cell, c);
            }
        }
    }

    /** A timestamp column, Arrow's timestamp of the column's own unit: a count of units since the epoch, eight
     *  little-endian bytes a cell; a cell the unit cannot hold exactly (a day with no time of day, an instant past
     *  the unit's range) is held beside them as its carrier. */
    static final class Timestamps extends Vector {
        final byte[] values;
        final Unit unit;
        private Object @com.legend.base.Nullable [] other;

        Timestamps(int capacity, Unit unit) {
            super(capacity);
            this.values = new byte[capacity << 3];
            this.unit = unit;
        }

        /** The instant {@code seconds} and {@code nanos} past the epoch held as its count of the column's unit;
         *  false where the unit does not hold it exactly (a finer digit, a count past a long), nothing written. */
        boolean put(int row, long seconds, int nanos) {
            if (nanos % unit.nanosEach != 0) {
                return false;
            }
            long per = unit.perSecond;
            long whole = seconds;
            long part = nanos / unit.nanosEach;
            if (whole < 0 && part != 0) {
                // a part of a second before the epoch is counted back from the second after it, so the lowest
                // count a long holds is reached without passing under it (the audit of 2026-12-15: the lowest
                // partial second was refused though its count fits, where the highest was held)
                whole++;
                part -= per;
            }
            if (whole > Long.MAX_VALUE / per || whole < Long.MIN_VALUE / per) {
                return false;
            }
            long lo = whole * per;
            long v = lo + part;
            if (part >= 0 ? v < lo : v > lo) {
                return false;
            }
            longAt(values, row << 3, v);
            return true;
        }

        @Override
        boolean plain() {
            return other == null;
        }

        @Override
        @com.legend.base.Nullable Object get(int row) {
            if (isNull(row)) {
                return null;
            }
            if (other != null && other[row] != null) {
                return other[row];
            }
            long v = longAt(values, row << 3);
            return com.legend.values.PureDateLiteral.fromDatabaseTimestamp(java.time.LocalDateTime.ofEpochSecond(
                    Math.floorDiv(v, unit.perSecond), (int) Math.floorMod(v, unit.perSecond) * unit.nanosEach,
                    java.time.ZoneOffset.UTC));
        }

        @Override
        void set(int row, @com.legend.base.Nullable Object cell, ExecutionPlan.Column c) {
            if (cell == null) {
                setNull(row);
                return;
            }
            if (other == null) {
                other = new Object[capacity];
            }
            other[row] = cell;
        }
    }

    /** A decimal column, Arrow's decimal128 at the column's scale: each cell's unscaled value, sixteen little-endian
     *  bytes; a cell written at another scale, or past 64 bits, is held beside them as its carrier. */
    static final class Decimals extends Vector {
        final byte[] values;
        final int scale;
        private Object @com.legend.base.Nullable [] other;

        Decimals(int capacity, int scale) {
            super(capacity);
            this.values = new byte[capacity << 4];
            this.scale = scale;
        }

        void put(int row, long unscaled) {
            longAt(values, row << 4, unscaled);
            longAt(values, (row << 4) + 8, unscaled >> 63);
        }

        @Override
        boolean plain() {
            return other == null;
        }

        @Override
        @com.legend.base.Nullable Object get(int row) {
            if (isNull(row)) {
                return null;
            }
            if (other != null && other[row] != null) {
                return other[row];
            }
            return java.math.BigDecimal.valueOf(longAt(values, row << 4), scale);
        }

        @Override
        void set(int row, @com.legend.base.Nullable Object cell, ExecutionPlan.Column c) {
            if (cell == null) {
                setNull(row);
                return;
            }
            if (other == null) {
                other = new Object[capacity];
            }
            other[row] = cell;
        }
    }

    /** Any other column: the session's carrier for each cell. */
    static final class Cells extends Vector {
        private final Object[] values;

        Cells(int capacity) {
            super(capacity);
            values = new Object[capacity];
        }

        @Override
        @com.legend.base.Nullable Object get(int row) {
            return values[row];
        }

        @Override
        void set(int row, @com.legend.base.Nullable Object cell, ExecutionPlan.Column c) {
            if (cell == null) {
                setNull(row);
            } else {
                values[row] = cell;
            }
        }
    }

    /** A tagged column: each cell's carrier in its slot's own kind, and the slot index beside it (the tag the decoders
     *  read with the row: {@link TaggedCell}); a cell that is no tagged cell refused by name. */
    static final class TaggedCells extends Vector {
        private final Object[] values;
        private final int[] tags;

        TaggedCells(int capacity) {
            super(capacity);
            values = new Object[capacity];
            tags = new int[capacity];
        }

        @Override
        @com.legend.base.Nullable Object get(int row) {
            return values[row];
        }

        @Override
        void set(int row, @com.legend.base.Nullable Object cell, ExecutionPlan.Column c) {
            switch (cell) {
                case null -> setNull(row);
                case TaggedCell t -> {
                    values[row] = t.value();
                    tags[row] = t.slot();
                }
                default -> throw new IllegalArgumentException("column '" + c.name() + "' (" + c.type() + ", slot "
                        + c.slot() + "): a tagged column's cell carries its tag (TaggedCell); a bare "
                        + cell.getClass().getSimpleName() + " " + cell + " does not");
            }
        }

        @Override
        int tag(int row, ExecutionPlan.Column c) {
            return isNull(row) ? -1 : tags[row];
        }
    }

    @Override
    public String toString() {
        StringBuilder b = new StringBuilder("Batch").append(columns.stream().map(ExecutionPlan.Column::name).toList())
                .append(" of ").append(size).append(':');
        for (int r = 0; r < size; r++) {
            b.append(' ').append(Arrays.toString(row(r).toArray()));
        }
        return b.toString();
    }
}
