package coconut.stats;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

final class StatisticsHistory {
    private static final long BUCKET_SECONDS = 15;
    private static final int CHART_POINTS = 48;

    private final TreeMap<Long, Bucket> buckets = new TreeMap<>();
    private double balance = Double.NaN;
    private boolean hasBaseline;

    private static final class Bucket {
        final Map<String, Long> blocks = new HashMap<>();
        long deaths;
        double balance = Double.NaN;
        double earned;
        double spent;
    }

    private Bucket bucket(long seconds) {
        return buckets.computeIfAbsent(seconds / BUCKET_SECONDS, ignored -> new Bucket());
    }

    void observeBalance(long seconds, double value) {
        if (!Double.isFinite(value) || (hasBaseline && value == balance)) return;
        Bucket bucket = bucket(seconds);
        if (hasBaseline) {
            double change = value - balance;
            if (change > 0) bucket.earned += change;
            else bucket.spent -= change;
        }
        balance = value;
        hasBaseline = true;
        bucket.balance = value;
    }

    void pauseBalance() {
        hasBaseline = false;
    }

    void clearMoney() {
        pauseBalance();
        balance = Double.NaN;
        for (Bucket bucket : buckets.values()) {
            bucket.balance = Double.NaN;
            bucket.earned = 0;
            bucket.spent = 0;
        }
    }

    void addBlock(long seconds, String block, int change) {
        bucket(seconds).blocks.compute(block, (key, count) -> {
            long next = (count == null ? 0 : count) + change;
            return next > 0 ? next : null;
        });
    }

    void death(long seconds) {
        bucket(seconds).deaths++;
    }

    Statistics.Snapshot snapshot(long seconds, int windowSeconds, Set<String> filter) {
        long end = seconds / BUCKET_SECONDS;
        long start = windowSeconds == 0 ? 0 : Math.max(0, end - windowSeconds / BUCKET_SECONDS);
        long stride = Math.max(1, (end - start + CHART_POINTS) / CHART_POINTS);
        long span = windowSeconds == 0 ? seconds : Math.min(seconds, windowSeconds);
        int pointCount = (int) ((end - start) / stride + 1);
        double[] latest = new double[pointCount];
        java.util.Arrays.fill(latest, Double.NaN);
        long[] blockCounts = new long[pointCount];

        Map<String, Long> blocks = new HashMap<>();
        double earned = 0;
        double spent = 0;
        long deaths = 0;
        for (var entry : buckets.subMap(start, true, end, true).entrySet()) {
            int index = (int) ((entry.getKey() - start) / stride);
            Bucket bucket = entry.getValue();
            if (Double.isFinite(bucket.balance)) latest[index] = bucket.balance;
            earned += bucket.earned;
            spent += bucket.spent;
            deaths += bucket.deaths;
            for (var block : bucket.blocks.entrySet()) {
                if (!filter.isEmpty() && !filter.contains(block.getKey())) continue;
                blocks.merge(block.getKey(), block.getValue(), Long::sum);
                blockCounts[index] += block.getValue();
            }
        }

        double carried = Double.NaN;
        for (Bucket earlier : buckets.headMap(start, false).descendingMap().values()) {
            if (Double.isFinite(earlier.balance)) {
                carried = earlier.balance;
                break;
            }
        }
        List<Statistics.Point> points = new ArrayList<>(pointCount);
        for (int i = 0; i < pointCount; i++) {
            if (Double.isFinite(latest[i])) carried = latest[i];
            long pointSecond = Math.min(seconds, (start + (i + 1) * stride) * BUCKET_SECONDS - 1);
            points.add(new Statistics.Point(pointSecond, carried, blockCounts[i]));
        }

        long totalBlocks = blocks.values().stream().mapToLong(Long::longValue).sum();
        return new Statistics.Snapshot(balance, earned, spent, totalBlocks, deaths,
            seconds, span, stride * BUCKET_SECONDS, List.copyOf(points), Map.copyOf(blocks));
    }
}
