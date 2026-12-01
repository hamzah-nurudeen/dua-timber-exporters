package com.duatimber.tally;

import java.util.List;
import java.util.Map;

/**
 * Immutable tally for a single manifest file.
 * Built privately on one worker thread and defensively copied on construction,
 * so no mutable collection ever crosses a thread boundary.
 */
public record ManifestResult(
        Map<String, Long> vesselTotals,
        long overweightContainers,
        List<String> warnings) {

    public ManifestResult {
        vesselTotals = Map.copyOf(vesselTotals);
        warnings = List.copyOf(warnings);
    }
}
