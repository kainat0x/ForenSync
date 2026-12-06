package com.forensync.benchmark;

import com.forensync.benchmark.EquivalenceVerifier.EquivalenceReport;
import com.forensync.core.FileDiscovery;
import com.forensync.engine.ForkJoinEngine;
import com.forensync.engine.SequentialEngine;
import com.forensync.engine.ThreadQueueEngine;
import com.forensync.engine.TriageEngine;
import com.forensync.model.BenchmarkResult;
import com.forensync.model.TriageConfig;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Orchestrates file discovery, optional JIT warmup, multi-run benchmarking across
 * Sequential, Thread+Queue, and Fork/Join engines, and Speedup/Efficiency calculation.
 */
public final class PerformanceComparator {

    @FunctionalInterface
    public interface ProgressListener {
        void onPhase(String phase, String detail);
    }

    public record ComparisonReport(
            TriageConfig config,
            long discoveryDurationNanos,
            int discoveredFiles,
            List<BenchmarkResult> results,
            EquivalenceReport equivalence
    ) {
        public BenchmarkResult baseline() {
            return results.get(0);
        }
    }

    private final List<TriageEngine> engines;

    public PerformanceComparator() {
        this(List.of(
                new SequentialEngine(),
                new ThreadQueueEngine(),
                new ForkJoinEngine()
        ));
    }

    public PerformanceComparator(List<TriageEngine> engines) {
        this.engines = List.copyOf(engines);
    }

    public ComparisonReport compare(TriageConfig config) throws IOException {
        return compare(config, null);
    }

    public ComparisonReport compare(TriageConfig config, ProgressListener listener) throws IOException {
        notifyListener(listener, "DISCOVERING", "Discovering evidence files in " + config.targetDirectory());
        long startDiscovery = System.nanoTime();
        List<Path> files = FileDiscovery.discoverFiles(config.targetDirectory());
        long discoveryNanos = System.nanoTime() - startDiscovery;

        if (config.includeWarmup() && !files.isEmpty()) {
            notifyListener(listener, "WARMUP", "Warming up JVM and filesystem cache across " + files.size() + " files");
            // Warm up all engines on a small slice for JIT compilation, plus full dataset via last engine for fair OS cache
            List<Path> warmupSlice = files.subList(0, Math.min(files.size(), 16));
            for (TriageEngine engine : engines) {
                engine.execute(warmupSlice, config);
            }
            engines.get(engines.size() - 1).execute(files, config);
        }

        List<BenchmarkResult> averagedResults = new ArrayList<>(engines.size());
        for (TriageEngine engine : engines) {
            notifyListener(listener, engine.mode().name(), "Executing " + engine.mode().getDisplayName());
            averagedResults.add(runAveraged(engine, files, config));
        }

        notifyListener(listener, "VERIFYING", "Computing speedup, efficiency, and cross-engine equivalence");
        long sequentialTotalNanos = averagedResults.isEmpty()
                ? 1L
                : Math.max(1L, averagedResults.get(0).totalDurationNanos());

        List<BenchmarkResult> normalized = new ArrayList<>(averagedResults.size());
        for (BenchmarkResult result : averagedResults) {
            normalized.add(result.withRelativeMetrics(sequentialTotalNanos));
        }

        EquivalenceReport equivalence = normalized.isEmpty()
                ? new EquivalenceReport(false, "No engines executed")
                : EquivalenceVerifier.verify(normalized.get(0), normalized);

        return new ComparisonReport(
                config,
                discoveryNanos,
                files.size(),
                normalized,
                equivalence
        );
    }

    private static void notifyListener(ProgressListener listener, String phase, String detail) {
        if (listener != null) {
            listener.onPhase(phase, detail);
        }
    }

    private BenchmarkResult runAveraged(TriageEngine engine, List<Path> files, TriageConfig config) {
        int runs = config.benchmarkRuns();
        long sumTriage = 0L;
        long sumSort = 0L;
        long sumTotal = 0L;
        long sumWaitEvents = 0L;
        BenchmarkResult last = null;

        for (int r = 0; r < runs; r++) {
            last = engine.execute(files, config);
            sumTriage += last.triageDurationNanos();
            sumSort += last.sortDurationNanos();
            sumTotal += last.totalDurationNanos();
            sumWaitEvents += last.queueWaitEvents();
        }

        long avgTriage = sumTriage / runs;
        long avgSort = sumSort / runs;
        long avgTotal = sumTotal / runs;
        long avgWait = sumWaitEvents / runs;

        return new BenchmarkResult(
                last.mode(),
                last.workerThreads(),
                last.filesProcessed(),
                last.totalBytesProcessed(),
                last.totalKeywordHits(),
                avgTriage,
                avgSort,
                avgTotal,
                1.0,
                100.0,
                TriageEngine.computeThroughputMBPerSec(last.totalBytesProcessed(), avgTotal),
                TriageEngine.computeFilesPerSec(last.filesProcessed(), avgTotal),
                avgWait,
                last.records(),
                last.sortedTimeline()
        );
    }
}
