// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.javaclasses;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * One Java file being written: its lines, and the imports its types need. A type is named by {@link #ref}, which
 * answers its simple name and imports it, or its full name where the simple one already means another type here: a
 * type of the file's package, a nested type, or one imported before. It also knows each method and constructor a type
 * of the file declares, by name and parameter types, and keeps every one declared a second time ({@link #twice}):
 * Java refuses such a type, so whoever writes the file refuses it first, by name.
 */
final class Src {
    private final String packageName;
    private final String unit;
    private final Map<String, String> bound = new HashMap<>();
    private final Set<String> imports = new TreeSet<>();
    private final Set<String> variables = new TreeSet<>();
    private final StringBuilder body = new StringBuilder();
    private final List<Scope> scopes = new ArrayList<>();
    private final List<String> twice = new ArrayList<>();
    private int depth;

    /** A body that is open: a type's holds the members declared in it so far. */
    private record Scope(boolean type, Set<String> members) {
    }

    private static final Pattern TYPE = Pattern.compile("(?:^|\\s)(?:class|interface|enum|record)\\s+\\w+");
    private static final Pattern MEMBER = Pattern.compile("(?:.*[\\s>\\]])?(\\w+)\\((.*)\\)(?:\\s+throws\\s.*)?;?");
    private static final Pattern MODIFIER = Pattern.compile("\\b(?:public|protected|private|static|final|abstract)\\b");
    private static final Pattern TEXT = Pattern.compile("\"(?:\\\\.|[^\"\\\\])*\"");
    private static final Pattern ANNOTATION = Pattern.compile("@[\\w.]+(?:\\([^()]*\\))?");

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
        begin(text);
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
        scopes.remove(scopes.size() - 1);
        return line(text);
    }

    /** A method a type declares without a body. */
    Src declaration(String text) {
        declare(text);
        return line(text);
    }

    /** The methods and constructors declared a second time in one type, each by its name and parameter types. */
    List<String> twice() {
        return twice;
    }

    /** The body {@code header} opens: a type's, or a member's or a statement's, which declares nothing. */
    private void begin(String header) {
        int paren = header.indexOf('(');
        boolean type = TYPE.matcher(paren < 0 ? header : header.substring(0, paren)).find();
        if (!type) {
            declare(header);
        }
        scopes.add(new Scope(type, new TreeSet<>()));
    }

    /** Notes {@code header} where it declares a method or a constructor of the type whose body is open. */
    private void declare(String header) {
        if (scopes.isEmpty() || !scopes.get(scopes.size() - 1).type()) {
            return;
        }
        String bare = ANNOTATION.matcher(TEXT.matcher(header).replaceAll("\"\"")).replaceAll("");
        Matcher member = MEMBER.matcher(bare);
        if (!member.matches()) {
            return;
        }
        // with nothing but modifiers before its name it is a constructor, which a method of that name is not
        boolean constructor = MODIFIER.matcher(bare.substring(0, member.start(1))).replaceAll("").strip().isEmpty();
        String key = (constructor ? "new " : "") + member.group(1) + "(" + String.join(", ", types(member.group(2)))
                + ")";
        if (!scopes.get(scopes.size() - 1).members().add(key)) {
            twice.add(key);
        }
    }

    /** The type of each parameter of {@code parameters}, which hold no annotation: its text less its name. */
    private static List<String> types(String parameters) {
        List<String> out = new ArrayList<>();
        int nested = 0;
        int from = 0;
        for (int i = 0; i <= parameters.length(); i++) {
            char c = i == parameters.length() ? ',' : parameters.charAt(i);
            if (c == '<') {
                nested++;
            } else if (c == '>') {
                nested--;
            } else if (c == ',' && nested == 0) {
                String one = parameters.substring(from, i).strip();
                int name = one.lastIndexOf(' ');
                if (name > 0) {
                    out.add(one.substring(0, name).replace(" ", ""));
                }
                from = i + 1;
            }
        }
        return out;
    }

    /** {@code head(parameters) tail}, on one line where it fits, else a parameter a line. */
    Src signature(String head, List<String> parameters, String tail) {
        String one = head + "(" + String.join(", ", parameters) + ")" + tail;
        if (tail.endsWith("{")) {
            String header = head + "(" + String.join(", ", parameters) + ")";
            begin(TYPE.matcher(head).find() ? head : header);
        }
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
