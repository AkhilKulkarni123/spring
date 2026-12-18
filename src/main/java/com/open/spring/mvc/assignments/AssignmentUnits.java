package com.open.spring.mvc.assignments;

/**
 * The one spelling rule for an assignment's unit, shared by the Pages sync (Assignment.unit) and
 * lesson requirements, so a requirement for unit "java:1" finds the lessons synced as "java:1".
 */
public final class AssignmentUnits {

    /** The unit column is VARCHAR(255); a unit is a short key such as "java:1" (topic:number). */
    public static final int MAX_LENGTH = 100;

    private AssignmentUnits() {
    }

    /**
     * The trimmed unit, or null when it is null or blank (no unit).
     *
     * @throws IllegalArgumentException when it is longer than {@link #MAX_LENGTH}
     */
    public static String normalize(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String unit = raw.trim();
        if (unit.length() > MAX_LENGTH) {
            throw new IllegalArgumentException("unit must be at most " + MAX_LENGTH + " characters");
        }
        return unit;
    }
}
