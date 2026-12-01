package com.duatimber.tally;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Immutable merged tally across all manifest files.
 */
public record TallyResult(
        Map<String, Long> vesselTotals,
        long overweightContainers,
        List<String> warnings) {

    public TallyResult {
        vesselTotals = Map.copyOf(vesselTotals);
        warnings = List.copyOf(warnings);
    }

    public long grandTotal() {
        long sum = 0;
        for (long kg : vesselTotals.values()) {
            sum += kg;
        }
        return sum;
    }

    /**
     * Merges per-file results in encounter order on a single thread.
     * Uses LinkedHashSet for O(1) warning deduplication while preserving
     * deterministic file-then-line order.
     */
    public static TallyResult merge(List<ManifestResult> partials) {
        Map<String, Long> totals = new LinkedHashMap<>();
        long overweight = 0;
        Set<String> uniqueWarnings = new LinkedHashSet<>();

        for (ManifestResult partial : partials) {
            partial.vesselTotals().forEach((vessel, kg) -> totals.merge(vessel, kg, Long::sum));
            overweight += partial.overweightContainers();
            uniqueWarnings.addAll(partial.warnings());
        }
        return new TallyResult(totals, overweight, List.copyOf(uniqueWarnings));
    }
}
