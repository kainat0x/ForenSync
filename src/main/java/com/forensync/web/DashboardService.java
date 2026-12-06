package com.forensync.web;

import com.forensync.benchmark.PerformanceComparator;
import com.forensync.benchmark.PerformanceComparator.ComparisonReport;
import com.forensync.model.TriageConfig;
import com.forensync.report.CaseReportExporter;
import com.forensync.report.CaseReportExporter.ExportedFiles;
import com.forensync.util.SampleEvidenceGenerator;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Thread-safe application service bridging the ForenSync Java backend engines
 * and the HTTP web dashboard.
 */
public final class DashboardService implements AutoCloseable {

    private static final Set<String> ALLOWED_REPORT_FILES = Set.of(
            "case-report.pdf",
            "case-report.md",
            "case-report.json",
            "evidence-inventory.csv",
            "forensic-timeline.csv"
    );

    public record StatusSnapshot(
            String phase,
            String message,
            boolean running,
            long startedAtMs,
            long updatedAtMs,
            String lastError
    ) {
    }

    public record StagedFileInfo(
            String name,
            long sizeBytes,
            Instant modifiedAt
    ) {
    }

    public record RunRequest(
            String targetDirectory,
            String caseId,
            String examiner,
            List<String> keywords,
            int threads,
            int runs,
            boolean warmup
    ) {
    }

    private final Path uploadDirectory;
    private final Path reportsDirectory;
    private final Path defaultSampleDirectory;
    private final PerformanceComparator comparator;
    private final ExecutorService executor;

    private final AtomicReference<Path> activeTargetDirectory = new AtomicReference<>();
    private final AtomicReference<ComparisonReport> latestReport = new AtomicReference<>();
    private final AtomicReference<ExportedFiles> latestExportedFiles = new AtomicReference<>();
    private final AtomicReference<StatusSnapshot> status;

    public DashboardService(Path uploadDirectory, Path reportsDirectory, Path defaultSampleDirectory) {
        this.uploadDirectory = uploadDirectory.toAbsolutePath().normalize();
        this.reportsDirectory = reportsDirectory.toAbsolutePath().normalize();
        this.defaultSampleDirectory = defaultSampleDirectory.toAbsolutePath().normalize();
        this.comparator = new PerformanceComparator();
        this.executor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "forensync-dashboard-runner");
            t.setDaemon(true);
            return t;
        });
        long now = System.currentTimeMillis();
        this.status = new AtomicReference<>(new StatusSnapshot(
                "IDLE",
                "Ready. Upload evidence, generate sample dataset, or specify a directory to analyze.",
                false,
                0L,
                now,
                null
        ));
    }

    public StatusSnapshot getStatus() {
        return status.get();
    }

    public ComparisonReport getLatestReport() {
        return latestReport.get();
    }

    public ExportedFiles getLatestExportedFiles() {
        return latestExportedFiles.get();
    }

    public Path getUploadDirectory() {
        return uploadDirectory;
    }

    public Path getReportsDirectory() {
        return reportsDirectory;
    }

    public Path getDefaultSampleDirectory() {
        return defaultSampleDirectory;
    }

    public Path getActiveTargetDirectory() {
        return activeTargetDirectory.get();
    }

    public void setActiveTargetDirectory(Path targetDirectory) {
        if (targetDirectory != null) {
            this.activeTargetDirectory.set(targetDirectory.toAbsolutePath().normalize());
        }
    }

    /**
     * Stages an uploaded evidence file inside {@link #uploadDirectory}, rejecting path traversal.
     */
    public StagedFileInfo saveUploadedFile(String rawFileName, byte[] content) throws IOException {
        String safeName = sanitizeFileName(rawFileName);
        Files.createDirectories(uploadDirectory);
        Path target = uploadDirectory.resolve(safeName).normalize();
        if (!target.startsWith(uploadDirectory)) {
            throw new IllegalArgumentException("Invalid upload file path: " + rawFileName);
        }
        Files.write(target, content);
        activeTargetDirectory.set(uploadDirectory);
        return new StagedFileInfo(safeName, content.length, Files.getLastModifiedTime(target).toInstant());
    }

    public int clearUploadedFiles() throws IOException {
        if (!Files.exists(uploadDirectory)) {
            return 0;
        }
        int deleted = 0;
        try (var stream = Files.walk(uploadDirectory)) {
            List<Path> paths = stream.sorted(Comparator.reverseOrder()).toList();
            for (Path p : paths) {
                if (!p.equals(uploadDirectory) && Files.deleteIfExists(p)) {
                    deleted++;
                }
            }
        }
        return deleted;
    }

    public List<StagedFileInfo> listStagedUploads() {
        if (!Files.exists(uploadDirectory)) {
            return List.of();
        }
        List<StagedFileInfo> files = new ArrayList<>();
        try (var stream = Files.list(uploadDirectory)) {
            stream.filter(Files::isRegularFile).forEach(p -> {
                try {
                    files.add(new StagedFileInfo(
                            uploadDirectory.relativize(p).toString().replace('\\', '/'),
                            Files.size(p),
                            Files.getLastModifiedTime(p).toInstant()
                    ));
                } catch (IOException ignored) {
                }
            });
        } catch (IOException ignored) {
        }
        files.sort(Comparator.comparing(StagedFileInfo::name));
        return files;
    }

    public List<StagedFileInfo> listReportFiles() {
        if (!Files.exists(reportsDirectory)) {
            return List.of();
        }
        List<StagedFileInfo> list = new ArrayList<>();
        for (String name : ALLOWED_REPORT_FILES) {
            Path p = reportsDirectory.resolve(name);
            if (Files.isRegularFile(p)) {
                try {
                    list.add(new StagedFileInfo(
                            name,
                            Files.size(p),
                            Files.getLastModifiedTime(p).toInstant()
                    ));
                } catch (IOException ignored) {
                }
            }
        }
        list.sort(Comparator.comparing(StagedFileInfo::name));
        return list;
    }

    public Path resolveSafeReportFile(String fileName) {
        if (fileName == null || !ALLOWED_REPORT_FILES.contains(fileName)) {
            return null;
        }
        Path candidate = reportsDirectory.resolve(fileName).normalize();
        if (!candidate.startsWith(reportsDirectory) || !Files.isRegularFile(candidate)) {
            return null;
        }
        return candidate;
    }

    public Path generateSampleEvidence(Path targetDir, int fileCount, int kbPerFile) throws IOException {
        Path resolved = (targetDir != null ? targetDir : defaultSampleDirectory).toAbsolutePath().normalize();
        SampleEvidenceGenerator.generate(resolved, fileCount, kbPerFile);
        activeTargetDirectory.set(resolved);
        return resolved;
    }

    /**
     * Submits a forensic triage + benchmark run asynchronously on the backend runner thread.
     */
    public synchronized boolean triggerAsyncRun(RunRequest req) {
        StatusSnapshot current = status.get();
        if (current.running()) {
            return false;
        }
        TriageConfig config = buildConfig(req);
        long startMs = System.currentTimeMillis();
        status.set(new StatusSnapshot("STARTING", "Initializing ForenSync engines...", true, startMs, startMs, null));

        executor.submit(() -> {
            try {
                executeInternal(config, startMs);
            } catch (Throwable t) {
                status.set(new StatusSnapshot(
                        "ERROR",
                        "Triage failed: " + safeErrorMessage(t),
                        false,
                        startMs,
                        System.currentTimeMillis(),
                        t.getClass().getSimpleName() + ": " + safeErrorMessage(t)
                ));
            }
        });
        return true;
    }

    public ComparisonReport runSynchronously(TriageConfig config) throws IOException {
        long startMs = System.currentTimeMillis();
        return executeInternal(config, startMs);
    }

    private ComparisonReport executeInternal(TriageConfig config, long startMs) throws IOException {
        activeTargetDirectory.set(config.targetDirectory().toAbsolutePath().normalize());
        ComparisonReport report = comparator.compare(config, (phase, detail) ->
                status.set(new StatusSnapshot(phase, detail, true, startMs, System.currentTimeMillis(), null))
        );
        status.set(new StatusSnapshot("EXPORTING", "Exporting PDF, Markdown, JSON, and CSV case reports...", true, startMs, System.currentTimeMillis(), null));
        ExportedFiles exported = CaseReportExporter.exportAll(report);
        PdfReportWriter.writeCaseReportPdf(report, config.outputDirectory());
        latestReport.set(report);
        latestExportedFiles.set(exported);

        status.set(new StatusSnapshot(
                "COMPLETED",
                String.format("Completed triage on %d file(s) with %d timeline event(s).",
                        report.discoveredFiles(),
                        report.baseline().sortedTimeline().size()),
                false,
                startMs,
                System.currentTimeMillis(),
                null
        ));
        return report;
    }

    public TriageConfig buildConfig(RunRequest req) {
        Path target;
        if (req.targetDirectory() != null && !req.targetDirectory().isBlank()) {
            target = Path.of(req.targetDirectory().trim()).toAbsolutePath().normalize();
        } else if (activeTargetDirectory.get() != null) {
            target = activeTargetDirectory.get();
        } else {
            throw new IllegalArgumentException("No target directory specified or uploaded.");
        }
        if (!Files.exists(target)) {
            throw new IllegalArgumentException("Target path does not exist: " + target);
        }

        String caseId = (req.caseId() != null && !req.caseId().isBlank())
                ? req.caseId().trim()
                : "CASE-" + LocalDate.now();
        String examiner = (req.examiner() != null && !req.examiner().isBlank())
                ? req.examiner().trim()
                : System.getProperty("user.name", "examiner");
        List<String> keywords = (req.keywords() != null)
                ? req.keywords()
                : List.of("password", "confidential", "exfiltrate", "bitcoin", "ransom");

        int threads = req.threads() >= 1
                ? Math.min(64, req.threads())
                : Math.max(2, Runtime.getRuntime().availableProcessors());
        int runs = Math.max(1, Math.min(10, req.runs()));

        return new TriageConfig(
                caseId,
                examiner,
                target,
                reportsDirectory,
                keywords,
                threads,
                256,
                16,
                256,
                10L * 1024L * 1024L,
                runs,
                req.warmup()
        );
    }

    static String sanitizeFileName(String rawFileName) {
        if (rawFileName == null || rawFileName.isBlank()) {
            throw new IllegalArgumentException("Filename is required");
        }
        String normalized = rawFileName.replace('\\', '/').trim();
        int slash = normalized.lastIndexOf('/');
        String base = slash >= 0 ? normalized.substring(slash + 1) : normalized;
        base = base.replaceAll("[^a-zA-Z0-9._-]", "_");
        if (base.isBlank() || ".".equals(base) || "..".equals(base) || base.startsWith(".")) {
            throw new IllegalArgumentException("Invalid filename: " + rawFileName);
        }
        if (base.length() > 180) {
            base = base.substring(0, 180);
        }
        return base;
    }

    private static String safeErrorMessage(Throwable t) {
        String msg = t.getMessage();
        return (msg == null || msg.isBlank()) ? t.getClass().getSimpleName() : msg;
    }

    @Override
    public void close() {
        executor.shutdownNow();
    }
}
