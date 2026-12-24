// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.javaclasses;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * The generated source on disk. Each file the generator writes carries its mark, so it never writes over a file a
 * person wrote, and it can tell which files of a folder are its own to refresh or remove.
 */
public final class JavaClassFiles {

    private JavaClassFiles() {
    }

    /** What a run did, or with {@code check} would do, to each file, by its path under the folder. */
    public record Outcome(List<String> written, List<String> unchanged, List<String> removed) {

        /** Whether the folder already held exactly the files asked for. */
        public boolean upToDate() {
            return written.isEmpty() && removed.isEmpty();
        }
    }

    /**
     * {@code files} under {@code folder}. With {@code clean}, a file the generator wrote there before that is not
     * among them is removed. With {@code check}, nothing is written or removed, and the outcome says what would be.
     * A file that is there and does not carry the generator's mark stops the run before anything changes.
     */
    public static Outcome write(Path folder, Map<String, String> files, boolean check, boolean clean)
            throws IOException {
        List<String> written = new ArrayList<>();
        List<String> unchanged = new ArrayList<>();
        List<String> removed = new ArrayList<>();
        for (Map.Entry<String, String> file : files.entrySet()) {
            Path at = folder.resolve(file.getKey());
            if (!Files.exists(at)) {
                written.add(file.getKey());
                continue;
            }
            String held = Files.readString(at, StandardCharsets.UTF_8);
            if (!marked(held)) {
                throw new IllegalArgumentException(at + " is there and legend-lite did not write it: it is left as it"
                        + " is, and nothing was written");
            }
            (held.equals(file.getValue()) ? unchanged : written).add(file.getKey());
        }
        if (clean && Files.isDirectory(folder)) {
            try (Stream<Path> all = Files.walk(folder)) {
                for (Path at : all.filter(p -> p.toString().endsWith(".java")).sorted().toList()) {
                    String path = folder.relativize(at).toString().replace('\\', '/');
                    if (!files.containsKey(path) && marked(Files.readString(at, StandardCharsets.UTF_8))) {
                        removed.add(path);
                    }
                }
            }
        }
        if (!check) {
            for (String path : written) {
                Path at = folder.resolve(path);
                Files.createDirectories(java.util.Objects.requireNonNull(at.getParent()));
                Files.writeString(at, java.util.Objects.requireNonNull(files.get(path)), StandardCharsets.UTF_8);
            }
            for (String path : removed) {
                Files.delete(folder.resolve(path));
            }
        }
        return new Outcome(written, unchanged, removed);
    }

    private static boolean marked(String text) {
        return text.lines().limit(200).anyMatch(line -> line.startsWith(JavaWriter.MARKER));
    }
}
