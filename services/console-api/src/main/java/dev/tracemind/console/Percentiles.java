package dev.tracemind.console;

import java.util.List;

final class Percentiles {

    private Percentiles() {
    }

    /** Nearest-rank percentile of microsecond samples, in milliseconds; null for an empty sample. */
    static Double nearestRankMs(List<Long> micros, double quantile) {
        if (micros.isEmpty()) {
            return null;
        }
        List<Long> sorted = micros.stream().sorted().toList();
        int rank = (int) Math.ceil(quantile * sorted.size());
        return sorted.get(Math.max(0, rank - 1)) / 1000.0;
    }
}
