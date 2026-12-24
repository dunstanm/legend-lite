// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.javaclasses;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * One Java file being written: its lines, and the imports its types need. A type is named by {@link #ref}, which
 * answers its simple name and imports it, or its full name where the simple one already means another type here: a
 * type of the file's package, a nested type, or one imported before.
 */
final class Src {
    private final String packageName;
    private final String unit;
    private final Map<String, String> bound = new HashMap<>();
    private final Set<String> imports = new TreeSet<>();
    private final Set<String> variables = new TreeSet<>();
    private final StringBuilder body = new StringBuilder();
    private int depth;

    Src(String packageName, Set<String> typesOfThePackage, String unit) {
        this.packageName = packageName;
        this.unit = unit;
        typesOfThePackage.forEach(name -> bound.put(name, packageName + "." + name));
    }

    /** The fields' and parameters' names: where one is also a type's simple name, the type is written in full, since
     *  the variable would be read in its place wherever a call is made on the type. */
    void variables(java.util.Collection<String> names) {
        variables.addAll(names);
    }

    /** A nested type's name, which hides every other type of that name inside the file. */
    void nested(String outer, String name) {
        bound.put(name, packageName + "." + outer + "." + name);
    }

    String ref(String type) {
        int dot = type.lastIndexOf('.');
        if (dot < 0 || type.indexOf('<') >= 0 || type.indexOf('[') >= 0) {
            return type;
        }
        String simple = type.substring(dot + 1);
        if (variables.contains(simple)) {
            return type;
        }
        String known = bound.get(simple);
        if (known != null) {
            return known.equals(type) ? simple : type;
        }
        bound.put(simple, type);
        String from = type.substring(0, dot);
        if (!from.equals("java.lang") && !from.equals(packageName)) {
            imports.add(type);
        }
        return simple;
    }

    Src line(String text) {
        if (!text.isEmpty()) {
            body.append(unit.repeat(depth)).append(text);
        }
        body.append('\n');
        return this;
    }

    Src blank() {
        return line("");
    }

    Src open(String text) {
        line(text + " {");
        depth++;
        return this;
    }

    /** The lines after a signature that ended in a brace are its body. */
    Src indent() {
        depth++;
        return this;
    }

    Src close() {
        return close("}");
    }

    Src close(String text) {
        depth--;
        return line(text);
    }

    /** {@code head(parameters) tail}, on one line where it fits, else a parameter a line. */
    Src signature(String head, List<String> parameters, String tail) {
        String one = head + "(" + String.join(", ", parameters) + ")" + tail;
        if (one.length() + unit.length() * depth <= 110 || parameters.size() < 2) {
            return line(one);
        }
        line(head + "(");
        depth += 2;
        for (int i = 0; i < parameters.size(); i++) {
            line(parameters.get(i) + (i < parameters.size() - 1 ? "," : ")" + tail));
        }
        depth -= 2;
        return this;
    }

    /** A Javadoc comment of {@code lines}, each already safe inside one; nothing where there is none. */
    Src javadoc(List<String> lines) {
        if (lines.isEmpty()) {
            return this;
        }
        if (lines.size() == 1) {
            return line("/** " + lines.get(0) + " */");
        }
        line("/**");
        lines.forEach(l -> line(l.isEmpty() ? " *" : " * " + l));
        return line(" */");
    }

    String text(String header, String marker) {
        StringBuilder out = new StringBuilder();
        if (!header.isEmpty()) {
            out.append("/*\n");
            for (String l : header.split("\\R")) {
                out.append(l.isEmpty() ? " *" : " * " + l.replace("*/", "* /")).append('\n');
            }
            out.append(" */\n");
        }
        out.append(marker).append("\n\npackage ").append(packageName).append(";\n\n");
        imports.forEach(i -> out.append("import ").append(i).append(";\n"));
        if (!imports.isEmpty()) {
            out.append('\n');
        }
        return out.append(body).toString();
    }
}
