package com.duatimber.domain;

import java.util.Objects;

/**
 * A single container consignment from a vessel manifest.
 *
 * Sealed so that adding a new consignment type (e.g. Transhipment next quarter)
 * forces the compiler to flag every exhaustive switch over Consignment until it
 * is handled.
 */
public sealed interface Consignment permits Consignment.Domestic, Consignment.Export {

    String DOMESTIC_CODE = "DOMESTIC";
    String EXPORT_CODE = "EXPORT";

    String vessel();
    String containerId();
    long weightKg();

    record Domestic(String vessel, String containerId, long weightKg) implements Consignment {
        public Domestic {
            validate(vessel, containerId, weightKg);
        }
    }

    record Export(String vessel, String containerId, long weightKg) implements Consignment {
        public Export {
            validate(vessel, containerId, weightKg);
        }
    }

    private static void validate(String vessel, String containerId, long weightKg) {
        if (Objects.requireNonNull(vessel, "vessel").isBlank()) {
            throw new IllegalArgumentException("vessel must not be blank");
        }
        if (Objects.requireNonNull(containerId, "containerId").isBlank()) {
            throw new IllegalArgumentException("containerId must not be blank");
        }
        if (weightKg < 0) {
            throw new IllegalArgumentException("weightKg must not be negative: " + weightKg);
        }
    }
}
