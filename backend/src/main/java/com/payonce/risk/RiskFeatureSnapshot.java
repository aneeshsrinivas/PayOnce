package com.payonce.risk;

public record RiskFeatureSnapshot(
        long amountPaise,
        int recentAttemptCount5m,
        int recentFailedAttemptCount1h,
        double recentFailureRatio,
        double amountToAverageRatio,
        double secondsSincePreviousAttempt,
        boolean historyAvailable
) {
}
