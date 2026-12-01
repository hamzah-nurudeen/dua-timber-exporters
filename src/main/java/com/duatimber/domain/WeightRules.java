package com.duatimber.domain;

/**
 * Legal weight limits and warning formatting for every consignment type.
 *
 * Deliberately uses exhaustive switch expressions with NO default branch:
 * adding a new Consignment subtype will fail compilation here until its
 * weight limit and label are explicitly defined.
 */
public final class WeightRules {

    public static final long DOMESTIC_LIMIT_KG = 28_000L;
    public static final long EXPORT_LIMIT_KG = 26_000L;

    private WeightRules() {}

    public static long legalLimitKg(Consignment consignment) {
        return switch (consignment) {
            case Consignment.Domestic d -> DOMESTIC_LIMIT_KG;
            case Consignment.Export e -> EXPORT_LIMIT_KG;
        };
    }

    public static String typeLabel(Consignment consignment) {
        return switch (consignment) {
            case Consignment.Domestic d -> "domestic";
            case Consignment.Export e -> "export";
        };
    }

    /** Strictly greater than the legal limit (exact limit is legal). */
    public static boolean isOverweight(Consignment consignment) {
        return consignment.weightKg() > legalLimitKg(consignment);
    }

    public static String warningMessage(Consignment consignment) {
        long limit = legalLimitKg(consignment);
        return "Overweight: " + consignment.containerId()
                + " on " + consignment.vessel()
                + ", " + consignment.weightKg() + " kg ("
                + typeLabel(consignment) + " limit " + limit + ")";
    }
}
