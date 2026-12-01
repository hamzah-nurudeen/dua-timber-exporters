package com.duatimber.tally;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class TallyResultTest {

    @Test
    void manifestResultDefensivelyCopiesAndIsUnmodifiable() {
        Map<String, Long> totals = new HashMap<>();
        totals.put("VESSEL_001", 50_000L);
        List<String> warnings = new ArrayList<>();
        warnings.add("W1");

        ManifestResult result = new ManifestResult(totals, 1, warnings);

        // Mutating caller collections after construction must not affect the record.
        totals.put("VESSEL_001", 999_999L);
        warnings.add("W2");

        assertEquals(Map.of("VESSEL_001", 50_000L), result.vesselTotals());
        assertEquals(List.of("W1"), result.warnings());
        assertThrows(UnsupportedOperationException.class, () -> result.vesselTotals().put("V2", 1L));
        assertThrows(UnsupportedOperationException.class, () -> result.warnings().add("W3"));
    }

    @Test
    void mergeSumsTotalsAndCountsAndDeduplicatesWarningsInOrder() {
        ManifestResult first = new ManifestResult(
                Map.of("VESSEL_001", 20_000L),
                2,
                List.of("W-A", "W-B"));
        ManifestResult second = new ManifestResult(
                Map.of("VESSEL_001", 30_000L, "VESSEL_002", 40_000L),
                1,
                List.of("W-B", "W-C"));

        TallyResult merged = TallyResult.merge(List.of(first, second));

        assertEquals(90_000L, merged.grandTotal());
        assertEquals(Map.of("VESSEL_001", 50_000L, "VESSEL_002", 40_000L), merged.vesselTotals());
        assertEquals(3L, merged.overweightContainers());
        assertEquals(List.of("W-A", "W-B", "W-C"), merged.warnings());
        assertThrows(UnsupportedOperationException.class, () -> merged.warnings().add("W-D"));
    }
}
