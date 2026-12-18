package com.open.spring.mvc.aiconnections;

/** Budget the required grading JSON, not the size or type of the submitted work. */
public record GroqOutputBudget(int maxCompletionTokens, boolean compact) {
    static final int CEILING = 800;

    public static GroqOutputBudget forHackCount(int hackCount) {
        if (hackCount < 0) throw new IllegalArgumentException("Hack count cannot be negative");
        long components = Math.max(1, hackCount);
        long normal = 512L + 96L * components;
        if (normal <= CEILING) return new GroqOutputBudget((int) normal, false);
        long compressed = 384L + 48L * components;
        return new GroqOutputBudget(compressed <= CEILING ? (int) compressed : 0, true);
    }

    public boolean fits() { return maxCompletionTokens > 0; }
}
