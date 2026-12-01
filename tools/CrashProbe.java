import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

// Diagnostic only: runs the ORIGINAL BatchTally.tally() and records which exception
// types kill worker threads, plus how many vessels survive in the totals map.
public class CrashProbe {
    public static void main(String[] args) throws Exception {
        int runs = args.length > 0 ? Integer.parseInt(args[0]) : 200;
        int threads = args.length > 1 ? Integer.parseInt(args[1]) : 16;
        Map<String, AtomicInteger> types = new ConcurrentHashMap<>();
        Map<String, String> firstFrame = new ConcurrentHashMap<>();
        Thread.setDefaultUncaughtExceptionHandler((t, ex) -> {
            String k = ex.getClass().getSimpleName();
            types.computeIfAbsent(k, x -> new AtomicInteger()).incrementAndGet();
            for (StackTraceElement el : ex.getStackTrace()) {
                if (el.getClassName().startsWith("BatchTally")) {
                    firstFrame.putIfAbsent(k, el.toString());
                    break;
                }
            }
        });
        int minVessels = Integer.MAX_VALUE, runsMissingVessels = 0;
        for (int i = 0; i < runs; i++) {
            BatchTally job = new BatchTally();
            job.tally(threads);
            int v = job.totals.size();
            minVessels = Math.min(minVessels, v);
            if (v != BatchTally.FILES) runsMissingVessels++;
        }
        System.out.println("runs=" + runs + " threads=" + threads);
        System.out.println("runs where totals map lost vessels: " + runsMissingVessels + " (fewest vessels seen: " + minVessels + " of " + BatchTally.FILES + ")");
        types.forEach((k, n) -> System.out.println("worker exception " + k + " x" + n + "  at " + firstFrame.get(k)));
    }
}
