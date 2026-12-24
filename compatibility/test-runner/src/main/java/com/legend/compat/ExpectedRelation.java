// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.compat;

import com.legend.protocol.Protocol;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The table a test's {@code Relation #{ ... }#} assertion expects, as the JSON tree the answer reads back to: legend-engine
 * reads it into JSON and compares that ({@code RelationResultHelper.relationElementToJson}). Its cells are text, read by
 * the answer's column types where the query answers a Relation, and by what each looks like where it does not.
 */
final class ExpectedRelation {

    /** The texts read as numbers; any other stays text where a number is due, and so differs from every number. */
    private static final Pattern WHOLE = Pattern.compile("[+-]?\\d{1,18}");
    private static final Pattern NUMBER = Pattern.compile("[+-]?(\\d+\\.?\\d*|\\.\\d+)([eE][+-]?\\d{1,4})?");

    private ExpectedRelation() {
    }

    /** {@code expected}'s rows, each an object by column; {@code types}: the answer's columns' types by name, null where
     *  the answer is no Relation. */
    static List<Map<String, Object>> rows(Protocol.PRelationElement expected,
            @com.legend.base.Nullable Map<String, String> types) {
        List<String> names = expected.columns().stream().map(ExpectedRelation::unquoted).toList();
        List<Map<String, Object>> out = new ArrayList<>();
        // a blank line is a row of nulls; the last one, which the closing ; stands on, is none
        List<List<String>> written = expected.rows();
        int last = written.size() - 1;
        if (last >= 0 && written.get(last).size() == 1 && written.get(last).get(0).isEmpty()) {
            written = written.subList(0, last);
        }
        for (List<String> row : written) {
            Map<String, Object> cells = new LinkedHashMap<>();
            for (int i = 0; i < names.size(); i++) {
                String name = names.get(i);
                // a column the answer has not is text, a cell the row leaves out is null
                cells.put(name, cell(i < row.size() ? unquoted(row.get(i)) : "",
                        types == null ? null : types.getOrDefault(name, "String")));
            }
            out.add(cells);
        }
        return out;
    }

    private static @com.legend.base.Nullable Object cell(String text, @com.legend.base.Nullable String type) {
        if (text.isEmpty() || text.equalsIgnoreCase("null")) {
            return null;
        }
        if (type == null) {
            return guessed(text);
        }
        int digits = type.indexOf('(');
        return switch (digits < 0 ? type : type.substring(0, digits)) {
            case "Integer" -> WHOLE.matcher(text).matches() ? (Object) Long.valueOf(text) : text;
            case "Float" -> NUMBER.matcher(text).matches() ? (Object) Double.valueOf(text) : text;
            case "Decimal" -> NUMBER.matcher(text).matches() ? new BigDecimal(text) : text;
            case "Number" -> WHOLE.matcher(text).matches() ? (Object) Long.valueOf(text)
                    : NUMBER.matcher(text).matches() ? new BigDecimal(text) : text;
            case "Boolean" -> bool(text);
            case "String", "Date", "StrictDate", "DateTime", "LatestDate", "StrictTime", "Byte" -> text;
            default -> guessed(text);
        };
    }

    private static Object guessed(String text) {
        return WHOLE.matcher(text).matches() ? (Object) Long.valueOf(text)
                : NUMBER.matcher(text).matches() ? (Object) Double.valueOf(text) : bool(text);
    }

    private static Object bool(String text) {
        return text.equalsIgnoreCase("true") ? Boolean.TRUE : text.equalsIgnoreCase("false") ? Boolean.FALSE : text;
    }

    /** A cell as the CSV reader reads it: one in quotes is what they hold, a doubled quote one. */
    private static String unquoted(String cell) {
        return cell.length() > 1 && cell.startsWith("\"") && cell.endsWith("\"")
                ? cell.substring(1, cell.length() - 1).replace("\"\"", "\"") : cell;
    }
}
