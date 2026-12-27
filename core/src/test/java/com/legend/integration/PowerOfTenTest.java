package com.legend.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.legend.exec.Sessions;
import com.legend.testbackend.StorelessRuntime;
import com.legend.testbackend.TestBackend;
import com.legend.testing.LaneFloor;
import com.legend.testing.Lean;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** Ten to a whole number is the number its text says, on every database and whatever machine it runs on. */
@org.junit.jupiter.api.extension.ExtendWith(LaneFloor.class)
class PowerOfTenTest {

    @Test
    void tenToAWholeNumberIsTheNumberItsTextSays() throws Exception {
        TestBackend backend = LaneFloor.backend();
        String rows = IntStream.rangeClosed(-306, 308).mapToObj(String::valueOf).collect(Collectors.joining("\n", "#TDS\nn:Integer\n", "\n#"));
        List<String> wrong = new ArrayList<>();
        try (Sessions.Session session = backend.openSession()) {
            Lean.Result read = Lean.run(backend.withStorelessRuntime(""), "|" + rows
                    + "->extend(~[here: r|10->pow($r.n->toOne()), before: r|10.0->pow($r.n->toOne() - 1)])", StorelessRuntime.RUNTIME, session);
            assertEquals(615, read.rows().size());
            for (List<Object> row : read.rows()) {
                int n = ((Number) row.get(0)).intValue();
                for (int i = 1; i <= 2; i++) {
                    if (((Number) row.get(i)).doubleValue() != Double.parseDouble("1e" + (n + 1 - i))) {
                        wrong.add("1e" + (n + 1 - i) + " read " + row.get(i));
                    }
                }
            }
        }
        assertEquals(List.of(), wrong, backend.name());
    }
}
