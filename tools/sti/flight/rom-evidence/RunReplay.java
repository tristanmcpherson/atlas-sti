import com.github.manevolent.atlas.logic.subaru.balance.CrankBalance;
import com.github.manevolent.atlas.logic.subaru.flight.CrankCpu;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/** Runs the production Java path on the built-in reference and demo, independent of the UI. */
public final class RunReplay {
    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("Usage: RunReplay <reference-directory>");
        for (String id : List.of("AE5R100V", "AE5R200V")) {
            byte[] stock = Files.readAllBytes(Path.of(args[0], id + ".hex"));
            for (var capture : List.of(CrankBalance.demoReference(), CrankBalance.demoRun(4))) {
                long start = System.nanoTime();
                var result = CrankCpu.run(stock, id, capture);
                System.out.printf(Locale.ROOT,
                        "%s | %s | %d edges | %d instructions | %d RPM points | %d windows | max %.9f RPM | %.3f s%n",
                        id, capture.name(), capture.edges().size(), result.steps(), result.samples().size(),
                        result.windows().size(), result.maxRpmError(), (System.nanoTime() - start) / 1e9);
                System.out.println(result.samples().getFirst());
                System.out.println(result.windows().getLast());
            }
        }
    }
}
