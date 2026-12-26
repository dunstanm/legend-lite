package com.legend.compiler.spec;

import com.legend.compiler.spec.edition.Edition;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/**
 * RECORD (docs/records/mapping-compile-2026-12-25): a model check timed on the JVM, as the plan's numbers table has
 * it. {@code Timed <model> <engine|lite> <runs>}: the median of the later half of the runs, and the fastest of them;
 * each run's text differs by a comment, so nothing held from one answers the next.
 */
public final class Timed {

    private Timed() {
    }

    public static void main(String[] args) throws Exception {
        String text = Files.readString(Path.of(args[0]));
        Edition edition = args[1].equals("engine") ? Edition.ENGINE : Edition.LITE;
        long[] ms = new long[Integer.parseInt(args[2])];
        for (int i = 0; i < ms.length; i++) {
            long from = System.nanoTime();
            com.legend.Compiler.compileFailures(text + "\n// run " + i + "\n", edition);
            ms[i] = (System.nanoTime() - from) / 1_000_000;
        }
        long[] warm = Arrays.copyOfRange(ms, ms.length / 2, ms.length);
        Arrays.sort(warm);
        System.out.println("median " + warm[warm.length / 2] + " ms, fastest " + warm[0] + " ms");
    }
}
