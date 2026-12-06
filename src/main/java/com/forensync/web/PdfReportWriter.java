package com.forensync.web;

import com.forensync.benchmark.PerformanceComparator.ComparisonReport;
import com.forensync.model.BenchmarkResult;
import com.forensync.model.EvidenceFileRecord;
import com.forensync.model.KeywordMatch;
import com.forensync.model.TimelineEvent;
import com.forensync.model.TriageConfig;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Zero-dependency PDF 1.4 case report generator for ForenSync using built-in Type1 Helvetica/Courier fonts.
 */
public final class PdfReportWriter {

    private static final int LINES_PER_PAGE = 48;
    private static final int MAX_LINE_CHARS = 95;

    private PdfReportWriter() {
    }

    public static Path writeCaseReportPdf(ComparisonReport report, Path outputDir) throws IOException {
        Files.createDirectories(outputDir);
        Path pdfPath = outputDir.resolve("case-report.pdf");
        byte[] pdfBytes = buildPdfBytes(report);
        Files.write(pdfPath, pdfBytes);
        return pdfPath;
    }

    public static byte[] buildPdfBytes(ComparisonReport report) {
        List<String> lines = buildLines(report);
        List<List<String>> pages = paginate(lines, LINES_PER_PAGE);

        int fontCourierId = 3;
        int fontBoldId = 4;
        int totalObjects = 4 + pages.size() * 2;

        List<byte[]> objects = new ArrayList<>(totalObjects);
        for (int i = 0; i < totalObjects; i++) {
            objects.add(new byte[0]);
        }

        StringBuilder kidsRef = new StringBuilder();
        for (int i = 0; i < pages.size(); i++) {
            int contentId = 5 + i * 2;
            int pageId = 6 + i * 2;
            kidsRef.append(pageId).append(" 0 R ");

            byte[] streamData = buildPageContentStream(pages.get(i), i + 1, pages.size());
            String contentObjHeader = contentId + " 0 obj\n<< /Length " + streamData.length + " >>\nstream\n";
            String contentObjFooter = "\nendstream\nendobj\n";
            objects.set(contentId - 1, concat(
                    contentObjHeader.getBytes(StandardCharsets.ISO_8859_1),
                    streamData,
                    contentObjFooter.getBytes(StandardCharsets.ISO_8859_1)
            ));

            String pageObj = pageId + " 0 obj\n"
                    + "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] "
                    + "/Resources << /Font << /F1 " + fontCourierId + " 0 R /F2 " + fontBoldId + " 0 R >> >> "
                    + "/Contents " + contentId + " 0 R >>\nendobj\n";
            objects.set(pageId - 1, pageObj.getBytes(StandardCharsets.ISO_8859_1));
        }

        objects.set(0, "1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n".getBytes(StandardCharsets.ISO_8859_1));
        objects.set(1, ("2 0 obj\n<< /Type /Pages /Kids [ " + kidsRef + "] /Count " + pages.size() + " >>\nendobj\n")
                .getBytes(StandardCharsets.ISO_8859_1));
        objects.set(2, "3 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Courier >>\nendobj\n"
                .getBytes(StandardCharsets.ISO_8859_1));
        objects.set(3, "4 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold >>\nendobj\n"
                .getBytes(StandardCharsets.ISO_8859_1));

        ByteArrayOutputStream out = new ByteArrayOutputStream(16384);
        writeAscii(out, "%PDF-1.4\n%ForenSync\n");

        int[] offsets = new int[totalObjects + 1];
        for (int i = 0; i < totalObjects; i++) {
            offsets[i + 1] = out.size();
            out.writeBytes(objects.get(i));
        }

        int xrefOffset = out.size();
        writeAscii(out, "xref\n0 " + (totalObjects + 1) + "\n");
        writeAscii(out, "0000000000 65535 f \n");
        for (int i = 1; i <= totalObjects; i++) {
            writeAscii(out, String.format(Locale.US, "%010d 00000 n \n", offsets[i]));
        }
        writeAscii(out, "trailer\n<< /Size " + (totalObjects + 1) + " /Root 1 0 R >>\n");
        writeAscii(out, "startxref\n" + xrefOffset + "\n%%EOF\n");
        return out.toByteArray();
    }

    private static List<String> buildLines(ComparisonReport report) {
        TriageConfig cfg = report.config();
        BenchmarkResult base = report.baseline();
        List<String> lines = new ArrayList<>();

        lines.add("##TITLE##ForenSync Digital Forensics Case Report");
        lines.add("Case ID       : " + cfg.caseId());
        lines.add("Examiner      : " + cfg.examiner());
        lines.add("Generated UTC : " + Instant.now());
        lines.add("Target Dir    : " + cfg.targetDirectory().toAbsolutePath().normalize());
        lines.add("Keywords      : " + (cfg.keywords().isEmpty() ? "<none>" : String.join(", ", cfg.keywords())));
        lines.add("Files / Bytes : " + base.filesProcessed() + " files (" + base.totalBytesProcessed() + " bytes)");
        lines.add("Keyword Hits  : " + base.totalKeywordHits() + " total hit(s)");
        lines.add("Timeline Evts : " + base.sortedTimeline().size() + " sorted event(s)");
        lines.add("Equivalence   : " + (report.equivalence().equivalent() ? "PASS" : "FAIL")
                + " - " + report.equivalence().summary());
        lines.add("");

        lines.add("##TITLE##1. Performance Comparison (Sequential vs. Parallel)");
        lines.add(String.format(Locale.US, "%-24s %4s %9s %8s %9s %8s %8s %9s",
                "Mode", "Thr", "TriageMs", "SortMs", "TotalMs", "Speedup", "Eff(%)", "MB/sec"));
        lines.add("-".repeat(88));
        for (BenchmarkResult r : report.results()) {
            lines.add(String.format(Locale.US, "%-24s %4d %9.2f %8.2f %9.2f %7.2fx %7.1f%% %9.2f",
                    shortMode(r.mode().name()),
                    r.workerThreads(),
                    r.triageMillis(),
                    r.sortMillis(),
                    r.totalMillis(),
                    r.speedup(),
                    r.efficiencyPercent(),
                    r.throughputMBPerSec()));
        }
        lines.add("");

        lines.add("##TITLE##2. Keyword Hits Summary");
        int hitRows = 0;
        for (EvidenceFileRecord rec : base.records()) {
            for (KeywordMatch km : rec.keywordMatches()) {
                lines.add(rec.relativePath() + " | kw=" + km.keyword()
                        + " | hits=" + km.hitCount() + " | lines=" + km.lineNumbers());
                hitRows++;
                if (hitRows >= 40) {
                    break;
                }
            }
            if (hitRows >= 40) {
                lines.add("... additional keyword hits available in case-report.md and dashboard.");
                break;
            }
        }
        if (hitRows == 0) {
            lines.add("No keyword matches found.");
        }
        lines.add("");

        lines.add("##TITLE##3. Evidence Inventory & SHA-256 (Up to 45 Files)");
        int recLimit = Math.min(45, base.records().size());
        for (int i = 0; i < recLimit; i++) {
            EvidenceFileRecord rec = base.records().get(i);
            lines.add(rec.relativePath() + " | " + rec.sizeBytes() + " B | " + rec.detectedType());
            lines.add("  SHA-256: " + rec.sha256());
        }
        if (base.records().size() > recLimit) {
            lines.add("... see evidence-inventory.csv for all " + base.records().size() + " files.");
        }
        lines.add("");

        lines.add("##TITLE##4. Chronological Timeline Preview (Up to 40 Events)");
        int evLimit = Math.min(40, base.sortedTimeline().size());
        for (int i = 0; i < evLimit; i++) {
            TimelineEvent ev = base.sortedTimeline().get(i);
            lines.add("[" + ev.timestamp() + "] " + ev.eventType() + " " + ev.relativePath());
        }
        if (base.sortedTimeline().size() > evLimit) {
            lines.add("... see forensic-timeline.csv for all " + base.sortedTimeline().size() + " events.");
        }

        List<String> wrapped = new ArrayList<>();
        for (String line : lines) {
            if (line.startsWith("##TITLE##") || line.length() <= MAX_LINE_CHARS) {
                wrapped.add(line);
            } else {
                for (int idx = 0; idx < line.length(); idx += MAX_LINE_CHARS) {
                    wrapped.add(line.substring(idx, Math.min(line.length(), idx + MAX_LINE_CHARS)));
                }
            }
        }
        return wrapped;
    }

    private static List<List<String>> paginate(List<String> lines, int perPage) {
        List<List<String>> pages = new ArrayList<>();
        for (int i = 0; i < lines.size(); i += perPage) {
            pages.add(lines.subList(i, Math.min(lines.size(), i + perPage)));
        }
        if (pages.isEmpty()) {
            pages.add(List.of("ForenSync Empty Report"));
        }
        return pages;
    }

    private static byte[] buildPageContentStream(List<String> pageLines, int pageNum, int totalPages) {
        StringBuilder sb = new StringBuilder(2048);
        sb.append("BT\n");
        int y = 752;
        for (String raw : pageLines) {
            boolean isTitle = raw.startsWith("##TITLE##");
            String text = isTitle ? raw.substring("##TITLE##".length()) : raw;
            sb.append(isTitle ? "/F2 11 Tf\n" : "/F1 8.5 Tf\n");
            sb.append("1 0 0 1 36 ").append(y).append(" Tm\n");
            sb.append('(').append(escapePdfString(text)).append(") Tj\n");
            y -= (isTitle ? 16 : 13);
        }
        sb.append("/F1 8 Tf\n1 0 0 1 36 24 Tm\n");
        sb.append("(ForenSync Case Report - Page ").append(pageNum).append(" of ").append(totalPages).append(") Tj\n");
        sb.append("ET");
        return sb.toString().getBytes(StandardCharsets.ISO_8859_1);
    }

    private static String escapePdfString(String text) {
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\\' || c == '(' || c == ')') {
                sb.append('\\').append(c);
            } else if (c >= 32 && c <= 126) {
                sb.append(c);
            } else {
                sb.append('?');
            }
        }
        return sb.toString();
    }

    private static String shortMode(String mode) {
        return switch (mode) {
            case "SEQUENTIAL" -> "Sequential";
            case "THREAD_QUEUE" -> "Threads+TaskQueue";
            case "FORK_JOIN" -> "ForkJoin+ParSort";
            default -> mode;
        };
    }

    private static void writeAscii(ByteArrayOutputStream out, String text) {
        out.writeBytes(text.getBytes(StandardCharsets.ISO_8859_1));
    }

    private static byte[] concat(byte[] a, byte[] b, byte[] c) {
        byte[] result = new byte[a.length + b.length + c.length];
        System.arraycopy(a, 0, result, 0, a.length);
        System.arraycopy(b, 0, result, a.length, b.length);
        System.arraycopy(c, 0, result, a.length + b.length, c.length);
        return result;
    }
}
