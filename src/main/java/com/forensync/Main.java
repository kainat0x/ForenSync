package com.forensync;

import com.forensync.benchmark.PerformanceComparator;
import com.forensync.benchmark.PerformanceComparator.ComparisonReport;
import com.forensync.model.TriageConfig;
import com.forensync.report.CaseReportExporter;
import com.forensync.report.CaseReportExporter.ExportedFiles;
import com.forensync.report.ConsolePrinter;
import com.forensync.util.SampleEvidenceGenerator;
import com.forensync.web.DashboardServer;
import com.forensync.web.DashboardService;

import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;

/**
 * CLI entry point for ForenSync: Parallel Digital Forensics Evidence Triage and Performance Comparison System.
 */
public final class Main {

    private Main() {
    }

    public static void main(String[] args) throws Exception {
        if (hasFlag(args, "--help") || hasFlag(args, "-h")) {
            printUsage();
            return;
        }

        Path sampleDir = getPathArg(args, "--generate-sample", null);
        int sampleFiles = getIntArg(args, "--sample-files", 120);
        int sampleKb = getIntArg(args, "--sample-kb", 64);

        if (sampleDir != null) {
            System.out.printf("Generating %d synthetic evidence files (~%d KB each) in %s...%n",
                    sampleFiles, sampleKb, sampleDir.toAbsolutePath().normalize());
            SampleEvidenceGenerator.generate(sampleDir, sampleFiles, sampleKb);
            System.out.println("Synthetic evidence dataset ready.");
        }

        Path targetDir = getPathArg(args, "--target", sampleDir);
        boolean dashboardMode = hasFlag(args, "--dashboard");
        int port = getIntArg(args, "--port", 8080);

        if (!dashboardMode && targetDir == null) {
            printUsage();
            System.err.println("\nError: Provide --target <dir>, --generate-sample <dir>, or --dashboard.");
            System.exit(1);
            return;
        }

        Path outputDir = getPathArg(args, "--output", Path.of("reports"));
        String caseId = getStringArg(args, "--case-id", "CASE-" + LocalDate.now());
        String examiner = getStringArg(args, "--examiner", System.getProperty("user.name", "examiner"));
        String keywordsRaw = getStringArg(args, "--keywords", "password,confidential,exfiltrate,bitcoin,ransom");
        List<String> keywords = keywordsRaw.isBlank()
                ? List.of()
                : Arrays.stream(keywordsRaw.split(","))
                        .map(String::trim)
                        .filter(s -> !s.isEmpty())
                        .toList();

        int defaultThreads = Math.max(2, Runtime.getRuntime().availableProcessors());
        int threads = getIntArg(args, "--threads", defaultThreads);
        int queueCapacity = getIntArg(args, "--queue-capacity", 256);
        int fjThreshold = getIntArg(args, "--fj-threshold", 16);
        int sortThreshold = getIntArg(args, "--sort-threshold", 256);
        int runs = getIntArg(args, "--runs", 1);
        boolean warmup = !hasFlag(args, "--no-warmup");

        if (dashboardMode) {
            DashboardService service = new DashboardService(
                    Path.of("uploaded-evidence"),
                    outputDir,
                    Path.of("demo-evidence")
            );
            if (targetDir != null) {
                TriageConfig initialConfig = new TriageConfig(
                        caseId, examiner, targetDir, outputDir, keywords,
                        threads, queueCapacity, fjThreshold, sortThreshold,
                        10L * 1024L * 1024L, runs, warmup
                );
                service.runSynchronously(initialConfig);
            }
            DashboardServer server = new DashboardServer(port, service, null);
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                server.close();
                service.close();
            }));
            server.start();
            System.out.println("============================================================================");
            System.out.println("  ForenSync Web Dashboard running at: " + server.getBaseUrl());
            System.out.println("  Press Ctrl+C to stop the server.");
            System.out.println("============================================================================");
            Thread.currentThread().join();
            return;
        }

        TriageConfig config = new TriageConfig(
                caseId,
                examiner,
                targetDir,
                outputDir,
                keywords,
                threads,
                queueCapacity,
                fjThreshold,
                sortThreshold,
                10L * 1024L * 1024L,
                runs,
                warmup
        );

        PerformanceComparator comparator = new PerformanceComparator();
        ComparisonReport report = comparator.compare(config);
        ExportedFiles exported = CaseReportExporter.exportAll(report);
        ConsolePrinter.printReport(report, exported);

        if (!report.equivalence().equivalent()) {
            System.err.println("ERROR: Parallel execution results did not match sequential baseline!");
            System.exit(2);
        }
    }

    private static boolean hasFlag(String[] args, String flag) {
        for (String arg : args) {
            if (flag.equals(arg)) {
                return true;
            }
        }
        return false;
    }

    private static String getStringArg(String[] args, String key, String defaultValue) {
        for (int i = 0; i < args.length - 1; i++) {
            if (key.equals(args[i])) {
                return args[i + 1];
            }
        }
        return defaultValue;
    }

    private static Path getPathArg(String[] args, String key, Path defaultValue) {
        String val = getStringArg(args, key, null);
        return val != null ? Path.of(val) : defaultValue;
    }

    private static int getIntArg(String[] args, String key, int defaultValue) {
        String val = getStringArg(args, key, null);
        if (val == null) {
            return defaultValue;
        }
        return Integer.parseInt(val);
    }

    private static void printUsage() {
        System.out.println("""
                ForenSync - Parallel Digital Forensics Evidence Triage & Performance Comparison System

                Usage:
                  java -cp out com.forensync.Main [options]

                Options:
                  --target <dir>           Evidence directory to analyze (defaults to --generate-sample if set)
                  --output <dir>           Directory for exported reports (default: reports)
                  --keywords <k1,k2,...>   Comma-separated keywords (default: password,confidential,exfiltrate,bitcoin,ransom)
                  --threads <n>            Worker threads / ForkJoin parallelism (default: CPU cores)
                  --queue-capacity <n>     Bounded EvidenceTaskQueue capacity (default: 256)
                  --fj-threshold <n>       Fork/Join leaf task file threshold (default: 16)
                  --sort-threshold <n>     Parallel Merge Sort leaf threshold (default: 256)
                  --runs <n>               Number of benchmark iterations to average (default: 1)
                  --no-warmup              Skip initial JIT warmup pass
                  --case-id <id>           Case identifier for reports
                  --examiner <name>        Examiner name for reports
                  --generate-sample <dir>  Generate deterministic synthetic evidence files in <dir>
                  --sample-files <n>       Number of synthetic files to generate (default: 120)
                  --sample-kb <n>          Approx size in KB per synthetic file (default: 64)
                  --dashboard              Start the interactive web dashboard server
                  --port <n>               Web dashboard port (default: 8080)
                  --help, -h               Show this help message
                """);
    }
}
