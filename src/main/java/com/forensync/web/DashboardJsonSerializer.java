package com.forensync.web;

import com.forensync.benchmark.PerformanceComparator.ComparisonReport;
import com.forensync.model.BenchmarkResult;
import com.forensync.model.EvidenceFileRecord;
import com.forensync.model.KeywordMatch;
import com.forensync.model.TimelineEvent;
import com.forensync.model.TimelineEvent.EventType;
import com.forensync.model.TriageConfig;
import com.forensync.web.DashboardService.StagedFileInfo;
import com.forensync.web.DashboardService.StatusSnapshot;

import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Zero-dependency JSON serializer and lightweight request-body parser for the ForenSync web API.
 */
public final class DashboardJsonSerializer {

    private DashboardJsonSerializer() {
    }

    public static String serializeStatus(DashboardService service) {
        StatusSnapshot s = service.getStatus();
        StringBuilder sb = new StringBuilder(512);
        sb.append("{\n");
        appendStatusFields(sb, s, "  ");
        sb.append(",\n");
        sb.append("  \"hasData\": ").append(service.getLatestReport() != null).append(",\n");
        sb.append("  \"activeTarget\": ").append(jsonString(pathOrNull(service.getActiveTargetDirectory()))).append(",\n");
        sb.append("  \"uploadDirectory\": ").append(jsonString(service.getUploadDirectory().toString())).append(",\n");
        sb.append("  \"reportsDirectory\": ").append(jsonString(service.getReportsDirectory().toString())).append("\n");
        sb.append("}");
        return sb.toString();
    }

    public static String serializeState(DashboardService service) {
        ComparisonReport report = service.getLatestReport();
        StatusSnapshot s = service.getStatus();
        List<StagedFileInfo> uploads = service.listStagedUploads();
        List<StagedFileInfo> reports = service.listReportFiles();

        StringBuilder sb = new StringBuilder(16384);
        sb.append("{\n");
        sb.append("  \"hasData\": ").append(report != null).append(",\n");

        sb.append("  \"status\": {\n");
        appendStatusFields(sb, s, "    ");
        sb.append("\n  },\n");

        sb.append("  \"system\": {\n");
        int cores = Runtime.getRuntime().availableProcessors();
        sb.append("    \"availableProcessors\": ").append(cores).append(",\n");
        sb.append("    \"defaultThreads\": ").append(Math.max(2, cores)).append(",\n");
        sb.append("    \"javaVersion\": ").append(jsonString(System.getProperty("java.version", "21"))).append(",\n");
        sb.append("    \"osName\": ").append(jsonString(System.getProperty("os.name", "unknown"))).append("\n");
        sb.append("  },\n");

        sb.append("  \"paths\": {\n");
        sb.append("    \"activeTarget\": ").append(jsonString(pathOrNull(service.getActiveTargetDirectory()))).append(",\n");
        sb.append("    \"uploadDirectory\": ").append(jsonString(service.getUploadDirectory().toString())).append(",\n");
        sb.append("    \"defaultSampleDirectory\": ").append(jsonString(service.getDefaultSampleDirectory().toString())).append(",\n");
        sb.append("    \"reportsDirectory\": ").append(jsonString(service.getReportsDirectory().toString())).append("\n");
        sb.append("  },\n");

        sb.append("  \"stagedUploads\": ");
        appendFileInfoList(sb, uploads, "  ");
        sb.append(",\n");

        sb.append("  \"exportedReports\": ");
        appendFileInfoList(sb, reports, "  ");

        if (report != null) {
            sb.append(",\n");
            appendReportPayload(sb, report);
        } else {
            sb.append("\n");
        }
        sb.append("}");
        return sb.toString();
    }

    private static void appendReportPayload(StringBuilder sb, ComparisonReport report) {
        TriageConfig cfg = report.config();
        BenchmarkResult baseline = report.baseline();
        List<EvidenceFileRecord> records = baseline.records();
        List<TimelineEvent> timeline = baseline.sortedTimeline();

        int matchingFiles = 0;
        int errorFiles = 0;
        int hiddenFiles = 0;
        int readOnlyFiles = 0;
        int symlinkFiles = 0;
        Map<String, CategoryStat> categoryMap = new LinkedHashMap<>();
        for (EvidenceFileRecord r : records) {
            if (r.totalKeywordHits() > 0) {
                matchingFiles++;
            }
            if (r.hasError()) {
                errorFiles++;
            }
            if (r.hidden()) {
                hiddenFiles++;
            }
            if (r.readOnly()) {
                readOnlyFiles++;
            }
            if (r.symbolicLink()) {
                symlinkFiles++;
            }
            String category = normalizeCategory(r.detectedType());
            CategoryStat stat = categoryMap.computeIfAbsent(category, k -> new CategoryStat());
            stat.count++;
            stat.bytes += r.sizeBytes();
        }

        Map<EventType, Integer> eventCounts = new EnumMap<>(EventType.class);
        for (EventType type : EventType.values()) {
            eventCounts.put(type, 0);
        }
        for (TimelineEvent ev : timeline) {
            eventCounts.merge(ev.eventType(), 1, Integer::sum);
        }

        sb.append("  \"caseInfo\": {\n");
        sb.append("    \"caseId\": ").append(jsonString(cfg.caseId())).append(",\n");
        sb.append("    \"examiner\": ").append(jsonString(cfg.examiner())).append(",\n");
        sb.append("    \"targetDirectory\": ").append(jsonString(cfg.targetDirectory().toAbsolutePath().normalize().toString())).append(",\n");
        sb.append("    \"outputDirectory\": ").append(jsonString(cfg.outputDirectory().toAbsolutePath().normalize().toString())).append(",\n");
        sb.append("    \"keywords\": ").append(jsonStringList(cfg.keywords())).append(",\n");
        sb.append("    \"threads\": ").append(cfg.threads()).append(",\n");
        sb.append("    \"queueCapacity\": ").append(cfg.queueCapacity()).append(",\n");
        sb.append("    \"forkJoinThreshold\": ").append(cfg.forkJoinThreshold()).append(",\n");
        sb.append("    \"parallelSortThreshold\": ").append(cfg.parallelSortThreshold()).append(",\n");
        sb.append("    \"benchmarkRuns\": ").append(cfg.benchmarkRuns()).append(",\n");
        sb.append("    \"includeWarmup\": ").append(cfg.includeWarmup()).append(",\n");
        sb.append("    \"discoveredFiles\": ").append(report.discoveredFiles()).append(",\n");
        sb.append("    \"discoveryDurationMs\": ").append(fmt(report.discoveryDurationNanos() / 1_000_000.0)).append("\n");
        sb.append("  },\n");

        sb.append("  \"summary\": {\n");
        sb.append("    \"totalEvidenceFiles\": ").append(report.discoveredFiles()).append(",\n");
        sb.append("    \"processedFiles\": ").append(baseline.filesProcessed()).append(",\n");
        sb.append("    \"matchingFiles\": ").append(matchingFiles).append(",\n");
        sb.append("    \"totalKeywordHits\": ").append(baseline.totalKeywordHits()).append(",\n");
        sb.append("    \"totalTimelineEvents\": ").append(timeline.size()).append(",\n");
        sb.append("    \"totalBytesProcessed\": ").append(baseline.totalBytesProcessed()).append(",\n");
        sb.append("    \"errorFiles\": ").append(errorFiles).append(",\n");
        sb.append("    \"hiddenFiles\": ").append(hiddenFiles).append(",\n");
        sb.append("    \"readOnlyFiles\": ").append(readOnlyFiles).append(",\n");
        sb.append("    \"symbolicLinks\": ").append(symlinkFiles).append("\n");
        sb.append("  },\n");

        sb.append("  \"equivalence\": {\n");
        sb.append("    \"equivalent\": ").append(report.equivalence().equivalent()).append(",\n");
        sb.append("    \"summary\": ").append(jsonString(report.equivalence().summary())).append("\n");
        sb.append("  },\n");

        sb.append("  \"benchmarks\": [\n");
        List<BenchmarkResult> results = report.results();
        for (int i = 0; i < results.size(); i++) {
            BenchmarkResult r = results.get(i);
            sb.append("    {\n");
            sb.append("      \"mode\": ").append(jsonString(r.mode().name())).append(",\n");
            sb.append("      \"displayName\": ").append(jsonString(r.mode().getDisplayName())).append(",\n");
            sb.append("      \"workerThreads\": ").append(r.workerThreads()).append(",\n");
            sb.append("      \"filesProcessed\": ").append(r.filesProcessed()).append(",\n");
            sb.append("      \"totalBytesProcessed\": ").append(r.totalBytesProcessed()).append(",\n");
            sb.append("      \"totalKeywordHits\": ").append(r.totalKeywordHits()).append(",\n");
            sb.append("      \"triageMs\": ").append(fmt(r.triageMillis())).append(",\n");
            sb.append("      \"sortMs\": ").append(fmt(r.sortMillis())).append(",\n");
            sb.append("      \"totalMs\": ").append(fmt(r.totalMillis())).append(",\n");
            sb.append("      \"speedup\": ").append(fmt(r.speedup())).append(",\n");
            sb.append("      \"efficiencyPercent\": ").append(fmt(r.efficiencyPercent())).append(",\n");
            sb.append("      \"throughputMBPerSec\": ").append(fmt(r.throughputMBPerSec())).append(",\n");
            sb.append("      \"filesPerSec\": ").append(fmt(r.filesPerSec())).append(",\n");
            sb.append("      \"queueWaitEvents\": ").append(r.queueWaitEvents()).append("\n");
            sb.append("    }").append(i + 1 < results.size() ? "," : "").append("\n");
        }
        sb.append("  ],\n");

        sb.append("  \"categories\": [\n");
        int catIdx = 0;
        int catSize = categoryMap.size();
        for (Map.Entry<String, CategoryStat> entry : categoryMap.entrySet()) {
            sb.append("    { \"category\": ").append(jsonString(entry.getKey()))
                    .append(", \"count\": ").append(entry.getValue().count)
                    .append(", \"totalBytes\": ").append(entry.getValue().bytes)
                    .append(" }").append(++catIdx < catSize ? "," : "").append("\n");
        }
        sb.append("  ],\n");

        sb.append("  \"timelineSummary\": {\n");
        sb.append("    \"CREATED\": ").append(eventCounts.get(EventType.CREATED)).append(",\n");
        sb.append("    \"MODIFIED\": ").append(eventCounts.get(EventType.MODIFIED)).append(",\n");
        sb.append("    \"ACCESSED\": ").append(eventCounts.get(EventType.ACCESSED)).append(",\n");
        sb.append("    \"KEYWORD_HIT\": ").append(eventCounts.get(EventType.KEYWORD_HIT)).append("\n");
        sb.append("  },\n");

        sb.append("  \"records\": [\n");
        for (int i = 0; i < records.size(); i++) {
            EvidenceFileRecord rec = records.get(i);
            sb.append("    {\n");
            sb.append("      \"relativePath\": ").append(jsonString(rec.relativePath())).append(",\n");
            sb.append("      \"sizeBytes\": ").append(rec.sizeBytes()).append(",\n");
            sb.append("      \"sha256\": ").append(jsonString(rec.sha256())).append(",\n");
            sb.append("      \"detectedType\": ").append(jsonString(rec.detectedType())).append(",\n");
            sb.append("      \"category\": ").append(jsonString(normalizeCategory(rec.detectedType()))).append(",\n");
            sb.append("      \"extension\": ").append(jsonString(rec.extension())).append(",\n");
            sb.append("      \"createdAt\": ").append(jsonString(rec.createdAt().toString())).append(",\n");
            sb.append("      \"modifiedAt\": ").append(jsonString(rec.modifiedAt().toString())).append(",\n");
            sb.append("      \"accessedAt\": ").append(jsonString(rec.accessedAt().toString())).append(",\n");
            sb.append("      \"hidden\": ").append(rec.hidden()).append(",\n");
            sb.append("      \"readOnly\": ").append(rec.readOnly()).append(",\n");
            sb.append("      \"symbolicLink\": ").append(rec.symbolicLink()).append(",\n");
            sb.append("      \"totalKeywordHits\": ").append(rec.totalKeywordHits()).append(",\n");
            sb.append("      \"errorMessage\": ").append(jsonString(rec.errorMessage())).append(",\n");
            sb.append("      \"keywordMatches\": ");
            appendKeywordMatches(sb, rec.keywordMatches());
            sb.append("\n    }").append(i + 1 < records.size() ? "," : "").append("\n");
        }
        sb.append("  ],\n");

        sb.append("  \"timeline\": [\n");
        for (int i = 0; i < timeline.size(); i++) {
            TimelineEvent ev = timeline.get(i);
            sb.append("    { \"timestamp\": ").append(jsonString(ev.timestamp().toString()))
                    .append(", \"eventType\": ").append(jsonString(ev.eventType().name()))
                    .append(", \"relativePath\": ").append(jsonString(ev.relativePath()))
                    .append(", \"detail\": ").append(jsonString(ev.detail()))
                    .append(" }").append(i + 1 < timeline.size() ? "," : "").append("\n");
        }
        sb.append("  ]\n");
    }

    private static void appendKeywordMatches(StringBuilder sb, List<KeywordMatch> matches) {
        if (matches.isEmpty()) {
            sb.append("[]");
            return;
        }
        sb.append("[");
        for (int i = 0; i < matches.size(); i++) {
            KeywordMatch m = matches.get(i);
            sb.append("{ \"keyword\": ").append(jsonString(m.keyword()))
                    .append(", \"hitCount\": ").append(m.hitCount())
                    .append(", \"lineNumbers\": ").append(m.lineNumbers())
                    .append(", \"firstSnippet\": ").append(jsonString(m.firstSnippet()))
                    .append(" }");
            if (i + 1 < matches.size()) {
                sb.append(", ");
            }
        }
        sb.append("]");
    }

    private static void appendFileInfoList(StringBuilder sb, List<StagedFileInfo> files, String indent) {
        if (files.isEmpty()) {
            sb.append("[]");
            return;
        }
        sb.append("[\n");
        for (int i = 0; i < files.size(); i++) {
            StagedFileInfo f = files.get(i);
            sb.append(indent).append("  { \"name\": ").append(jsonString(f.name()))
                    .append(", \"sizeBytes\": ").append(f.sizeBytes())
                    .append(", \"modifiedAt\": ").append(jsonString(f.modifiedAt().toString()))
                    .append(" }").append(i + 1 < files.size() ? "," : "").append("\n");
        }
        sb.append(indent).append("]");
    }

    private static void appendStatusFields(StringBuilder sb, StatusSnapshot s, String indent) {
        sb.append(indent).append("\"phase\": ").append(jsonString(s.phase())).append(",\n");
        sb.append(indent).append("\"message\": ").append(jsonString(s.message())).append(",\n");
        sb.append(indent).append("\"running\": ").append(s.running()).append(",\n");
        sb.append(indent).append("\"startedAtMs\": ").append(s.startedAtMs()).append(",\n");
        sb.append(indent).append("\"updatedAtMs\": ").append(s.updatedAtMs()).append(",\n");
        sb.append(indent).append("\"lastError\": ").append(jsonString(s.lastError()));
    }

    private static String normalizeCategory(String detectedType) {
        if (detectedType == null || detectedType.isBlank()) {
            return "Other / Unknown";
        }
        if (detectedType.equals("text/log")) {
            return "Log Files";
        }
        if (detectedType.equals("text/csv")) {
            return "CSV Data";
        }
        if (detectedType.equals("application/json") || detectedType.equals("application/xml")) {
            return "Structured Text (JSON/XML)";
        }
        if (detectedType.startsWith("text/")) {
            return "Plain Text";
        }
        if (detectedType.startsWith("image/")) {
            return "Images (PNG/JPEG/GIF)";
        }
        if (detectedType.equals("application/pdf")) {
            return "PDF Documents";
        }
        if (detectedType.equals("application/zip") || detectedType.equals("application/gzip")) {
            return "Archives (ZIP/GZIP)";
        }
        if (detectedType.equals("application/x-dosexec") || detectedType.equals("application/x-elf")) {
            return "Executables (PE/ELF)";
        }
        if (detectedType.equals("application/x-sqlite3")) {
            return "SQLite Databases";
        }
        return "Binary / Other";
    }

    private static final class CategoryStat {
        int count;
        long bytes;
    }

    public static Map<String, String> parseFlatJsonObject(String json) {
        Map<String, String> result = new LinkedHashMap<>();
        if (json == null) {
            return result;
        }
        String src = json.trim();
        if (src.isEmpty() || !src.startsWith("{")) {
            return result;
        }

        int i = 1;
        int len = src.length();
        while (i < len) {
            i = skipWhitespaceAndCommas(src, i);
            if (i >= len || src.charAt(i) == '}') {
                break;
            }
            if (src.charAt(i) != '"') {
                break;
            }
            ParsedToken keyToken = readJsonString(src, i);
            i = skipWhitespace(src, keyToken.nextIndex);
            if (i >= len || src.charAt(i) != ':') {
                break;
            }
            i = skipWhitespace(src, i + 1);
            if (i >= len) {
                break;
            }
            char c = src.charAt(i);
            if (c == '"') {
                ParsedToken valToken = readJsonString(src, i);
                result.put(keyToken.value, valToken.value);
                i = valToken.nextIndex;
            } else {
                int start = i;
                while (i < len && src.charAt(i) != ',' && src.charAt(i) != '}' && !Character.isWhitespace(src.charAt(i))) {
                    i++;
                }
                String raw = src.substring(start, i);
                if (!"null".equals(raw)) {
                    result.put(keyToken.value, raw);
                }
            }
        }
        return result;
    }

    private record ParsedToken(String value, int nextIndex) {
    }

    private static ParsedToken readJsonString(String src, int quoteStart) {
        StringBuilder sb = new StringBuilder();
        int i = quoteStart + 1;
        int len = src.length();
        while (i < len) {
            char c = src.charAt(i++);
            if (c == '"') {
                return new ParsedToken(sb.toString(), i);
            }
            if (c == '\\' && i < len) {
                char esc = src.charAt(i++);
                switch (esc) {
                    case '"', '\\', '/' -> sb.append(esc);
                    case 'b' -> sb.append('\b');
                    case 'f' -> sb.append('\f');
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    case 't' -> sb.append('\t');
                    case 'u' -> {
                        if (i + 4 <= len) {
                            int code = Integer.parseInt(src.substring(i, i + 4), 16);
                            sb.append((char) code);
                            i += 4;
                        }
                    }
                    default -> sb.append(esc);
                }
            } else {
                sb.append(c);
            }
        }
        return new ParsedToken(sb.toString(), i);
    }

    private static int skipWhitespace(String s, int i) {
        while (i < s.length() && Character.isWhitespace(s.charAt(i))) {
            i++;
        }
        return i;
    }

    private static int skipWhitespaceAndCommas(String s, int i) {
        while (i < s.length() && (Character.isWhitespace(s.charAt(i)) || s.charAt(i) == ',')) {
            i++;
        }
        return i;
    }

    private static String pathOrNull(java.nio.file.Path p) {
        return p != null ? p.toString() : null;
    }

    private static String fmt(double val) {
        return String.format(Locale.US, "%.4f", val);
    }

    private static String jsonStringList(List<String> items) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < items.size(); i++) {
            sb.append(jsonString(items.get(i)));
            if (i + 1 < items.size()) {
                sb.append(", ");
            }
        }
        sb.append("]");
        return sb.toString();
    }

    public static String jsonString(String value) {
        if (value == null) {
            return "null";
        }
        StringBuilder sb = new StringBuilder(value.length() + 4);
        sb.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format(Locale.US, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
        return sb.toString();
    }

    public static String errorJson(String message) {
        return "{ \"error\": " + jsonString(message) + " }";
    }
}
