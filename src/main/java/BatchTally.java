import com.duatimber.cli.TallyRunner;
import com.duatimber.tools.SampleDataGenerator;
import com.duatimber.tools.StressHarness;

import java.io.IOException;

/**
 * CLI entry point for Dua Timber Exporters' daily manifest tally.
 *
 * Kept in the default package so existing {@code java -cp target/classes BatchTally ...}
 * and {@code java -jar target/dua-timber-exporters.jar ...} commands remain compatible.
 */
public final class BatchTally {

    private BatchTally() {}

    public static void main(String[] args) {
        String cmd = args.length > 0 ? args[0] : "run";
        int exitCode = switch (cmd) {
            case "generate" -> runGenerate();
            case "stress" -> StressHarness.run(args, TallyRunner.DEFAULT_DATA_DIR, System.out, System.err);
            case "run" -> TallyRunner.run(args, 1, System.out, System.err);
            default -> TallyRunner.run(args, 0, System.out, System.err);
        };
        if (exitCode != 0) {
            System.exit(exitCode);
        }
    }

    private static int runGenerate() {
        try {
            SampleDataGenerator.generate(TallyRunner.DEFAULT_DATA_DIR, System.out);
            return 0;
        } catch (IOException e) {
            System.err.println("Data generation failed: " + e.getMessage());
            return 1;
        }
    }
}
