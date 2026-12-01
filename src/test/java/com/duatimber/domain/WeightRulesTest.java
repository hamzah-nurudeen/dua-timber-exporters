package com.duatimber.domain;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class WeightRulesTest {

    @Test
    void domesticLimitUsesStrictGreaterThanBoundary() {
        // Sample data maxes out at 26,599 kg, so domestic overweight is never hit by the harness.
        Consignment atLimit = new Consignment.Domestic("VESSEL_001", "DUA001-01", 28_000);
        Consignment overLimit = new Consignment.Domestic("VESSEL_001", "DUA001-02", 28_001);

        assertEquals(28_000L, WeightRules.legalLimitKg(atLimit));
        assertFalse(WeightRules.isOverweight(atLimit));
        assertTrue(WeightRules.isOverweight(overLimit));
    }

    @Test
    void exportLimitUsesStrictGreaterThanBoundary() {
        Consignment atLimit = new Consignment.Export("VESSEL_001", "DUA001-01", 26_000);
        Consignment overLimit = new Consignment.Export("VESSEL_001", "DUA001-02", 26_001);

        assertEquals(26_000L, WeightRules.legalLimitKg(atLimit));
        assertFalse(WeightRules.isOverweight(atLimit));
        assertTrue(WeightRules.isOverweight(overLimit));
    }

    @Test
    void warningMessageMatchesOriginalFormatExactly() {
        Consignment domestic = new Consignment.Domestic("VESSEL_007", "DUA007-12", 28_500);
        Consignment export = new Consignment.Export("VESSEL_001", "DUA001-23", 26_334);

        assertEquals(
                "Overweight: DUA007-12 on VESSEL_007, 28500 kg (domestic limit 28000)",
                WeightRules.warningMessage(domestic));
        assertEquals(
                "Overweight: DUA001-23 on VESSEL_001, 26334 kg (export limit 26000)",
                WeightRules.warningMessage(export));
    }

    @Test
    void consignmentRejectsBlankFieldsAndNegativeWeight() {
        assertThrows(IllegalArgumentException.class, () -> new Consignment.Domestic(" ", "DUA001-01", 20_000));
        assertThrows(IllegalArgumentException.class, () -> new Consignment.Export("VESSEL_001", "", 20_000));
        assertThrows(IllegalArgumentException.class, () -> new Consignment.Domestic("VESSEL_001", "DUA001-01", -1));
    }
}
