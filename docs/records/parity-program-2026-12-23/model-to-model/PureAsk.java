import java.nio.file.*;
import java.util.*;
import java.util.regex.*;
import org.eclipse.collections.impl.factory.Lists;
import org.finos.legend.pure.m3.navigation.*;
import org.finos.legend.pure.m3.serialization.runtime.PureRuntime;
import org.finos.legend.pure.m4.coreinstance.CoreInstance;
import org.finos.legend.pure.runtime.java.interpreted.FunctionExecutionInterpreted;
import org.finos.legend.pure.runtime.java.interpreted.testHelper.PureTestBuilderInterpreted;

/** PureAsk <file.pure>...: each function `ask::q_<name>(): String[*]` of the file run by legend-pure's own interpreter, its values printed. */
public class PureAsk {
    public static void main(String[] a) throws Exception {
        long t = System.currentTimeMillis();
        FunctionExecutionInterpreted ex = PureTestBuilderInterpreted.getFunctionExecutionInterpreted();
        System.out.println("READY " + (System.currentTimeMillis() - t) + " ms");
        PureRuntime rt = ex.getPureRuntime();
        ProcessorSupport ps = rt.getProcessorSupport();
        for (String file : a) {
            String text = Files.readString(Path.of(file));
            String id = "ask_" + Path.of(file).getFileName().toString().replaceAll("[^A-Za-z0-9.]", "_");
            try { rt.createInMemorySource(id, text); rt.compile(); }
            catch (Throwable e) { System.out.println("COMPILE " + file + ": " + first(e)); try { rt.delete(id); rt.compile(); } catch (Throwable x) { System.out.println("  and undoing it: " + first(x)); } continue; }
            Matcher m = Pattern.compile("function ask::(q_\\w+)\\(\\)").matcher(text);
            while (m.find()) {
                CoreInstance f = rt.getFunction("ask::" + m.group(1) + "():String[*]");
                if (f == null) { System.out.println("P " + m.group(1) + " = no such function"); continue; }
                try {
                    CoreInstance r = ex.start(f, Lists.immutable.<CoreInstance>empty());
                    List<String> out = new ArrayList<>();
                    for (CoreInstance v : Instance.getValueForMetaPropertyToManyResolved(r, M3Properties.values, ps)) out.add(v.getName());
                    System.out.println("P " + m.group(1) + " = " + out);
                } catch (Throwable e) { System.out.println("P " + m.group(1) + " = !! " + first(e)); }
            }
            try { rt.delete(id); rt.compile(); } catch (Throwable x) { System.out.println("  undoing: " + first(x)); }
        }
        System.exit(0);
    }
    static String first(Throwable e) {
        Throwable c = e; while (c.getCause() != null && c.getCause() != c) c = c.getCause();
        String s = String.valueOf(c.getMessage() == null ? c.toString() : c.getMessage()).replace('\n', ' ');
        return s.length() > 420 ? s.substring(0, 420) : s;
    }
}
