package com.forensync.web;

import com.forensync.web.DashboardService.RunRequest;
import com.forensync.web.DashboardService.StagedFileInfo;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;

/**
 * Embedded zero-dependency HTTP server powered by {@link HttpServer} that exposes the
 * ForenSync web dashboard UI and REST JSON endpoints backed by {@link DashboardService}.
 */
public final class DashboardServer implements AutoCloseable {

    private static final int MAX_UPLOAD_BYTES = 50 * 1024 * 1024;

    private final HttpServer server;
    private final DashboardService service;
    private final Path webRoot;

    public DashboardServer(int port, DashboardService service, Path webRoot) throws IOException {
        this.service = service;
        this.webRoot = resolveWebRoot(webRoot);
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        this.server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        registerRoutes();
    }

    public void start() {
        server.start();
    }

    public int getPort() {
        return server.getAddress().getPort();
    }

    public String getBaseUrl() {
        return "http://127.0.0.1:" + getPort();
    }

    private void registerRoutes() {
        server.createContext("/api/status", this::handleStatus);
        server.createContext("/api/state", this::handleState);
        server.createContext("/api/run", this::handleRun);
        server.createContext("/api/sample/generate", this::handleSampleGenerate);
        server.createContext("/api/evidence/upload", this::handleUpload);
        server.createContext("/api/evidence/clear", this::handleClearUploads);
        server.createContext("/api/hash/verify", this::handleHashVerify);
        server.createContext("/api/reports/content", exchange -> handleReportRead(exchange, false));
        server.createContext("/api/reports/download", exchange -> handleReportRead(exchange, true));
        server.createContext("/", this::handleStaticAsset);
    }

    private void handleStatus(HttpExchange ex) throws IOException {
        if (!requireMethod(ex, "GET")) {
            return;
        }
        sendJson(ex, 200, DashboardJsonSerializer.serializeStatus(service));
    }

    private void handleState(HttpExchange ex) throws IOException {
        if (!requireMethod(ex, "GET")) {
            return;
        }
        sendJson(ex, 200, DashboardJsonSerializer.serializeState(service));
    }

    private void handleRun(HttpExchange ex) throws IOException {
        if (!requireMethod(ex, "POST")) {
            return;
        }
        try {
            String body = readBodyUtf8(ex);
            Map<String, String> payload = DashboardJsonSerializer.parseFlatJsonObject(body);

            String targetDir = payload.get("targetDirectory");
            String caseId = payload.get("caseId");
            String examiner = payload.get("examiner");
            String keywordsRaw = payload.get("keywords");
            List<String> keywords = keywordsRaw == null
                    ? null
                    : (keywordsRaw.isBlank()
                            ? List.of()
                            : Arrays.stream(keywordsRaw.split(","))
                                    .map(String::trim)
                                    .filter(s -> !s.isEmpty())
                                    .toList());

            int threads = parseIntOrDefault(payload.get("threads"), Math.max(2, Runtime.getRuntime().availableProcessors()));
            int runs = parseIntOrDefault(payload.get("runs"), 1);
            boolean warmup = parseBooleanOrDefault(payload.get("warmup"), true);

            RunRequest req = new RunRequest(targetDir, caseId, examiner, keywords, threads, runs, warmup);
            boolean started = service.triggerAsyncRun(req);
            if (!started) {
                sendJson(ex, 409, DashboardJsonSerializer.errorJson("A forensic triage run is already in progress."));
                return;
            }
            sendJson(ex, 202, "{ \"started\": true, \"message\": \"Forensic triage started\" }");
        } catch (IllegalArgumentException e) {
            sendJson(ex, 400, DashboardJsonSerializer.errorJson(e.getMessage()));
        } catch (Exception e) {
            sendJson(ex, 500, DashboardJsonSerializer.errorJson("Failed to start triage: " + e.getMessage()));
        }
    }

    private void handleSampleGenerate(HttpExchange ex) throws IOException {
        if (!requireMethod(ex, "POST")) {
            return;
        }
        try {
            String body = readBodyUtf8(ex);
            Map<String, String> payload = DashboardJsonSerializer.parseFlatJsonObject(body);
            int fileCount = Math.max(1, Math.min(2000, parseIntOrDefault(payload.get("fileCount"), 80)));
            int kbPerFile = Math.max(1, Math.min(2048, parseIntOrDefault(payload.get("kbPerFile"), 32)));
            boolean autoRun = parseBooleanOrDefault(payload.get("autoRun"), true);
            String customDir = payload.get("targetDirectory");
            Path sampleDir = (customDir != null && !customDir.isBlank()) ? Path.of(customDir.trim()) : null;

            Path generated = service.generateSampleEvidence(sampleDir, fileCount, kbPerFile);
            if (autoRun) {
                int threads = parseIntOrDefault(payload.get("threads"), Math.max(2, Runtime.getRuntime().availableProcessors()));
                int runs = parseIntOrDefault(payload.get("runs"), 2);
                String keywordsRaw = payload.get("keywords");
                List<String> keywords = keywordsRaw == null || keywordsRaw.isBlank()
                        ? List.of("password", "confidential", "exfiltrate", "bitcoin", "ransom")
                        : Arrays.stream(keywordsRaw.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
                service.triggerAsyncRun(new RunRequest(
                        generated.toString(),
                        payload.get("caseId"),
                        payload.get("examiner"),
                        keywords,
                        threads,
                        runs,
                        true
                ));
            }
            sendJson(ex, 200, "{ \"generated\": true, \"targetDirectory\": "
                    + DashboardJsonSerializer.jsonString(generated.toString())
                    + ", \"fileCount\": " + fileCount + ", \"autoRun\": " + autoRun + " }");
        } catch (Exception e) {
            sendJson(ex, 500, DashboardJsonSerializer.errorJson("Failed to generate sample evidence: " + e.getMessage()));
        }
    }

    private void handleUpload(HttpExchange ex) throws IOException {
        if (!requireMethod(ex, "POST")) {
            return;
        }
        try {
            String rawFilename = ex.getRequestHeaders().getFirst("X-Filename");
            if (rawFilename != null && !rawFilename.isBlank()) {
                rawFilename = URLDecoder.decode(rawFilename, StandardCharsets.UTF_8);
            } else {
                Map<String, String> query = parseQueryParams(ex.getRequestURI().getRawQuery());
                rawFilename = query.get("filename");
            }

            byte[] bodyBytes = readBodyBytes(ex, MAX_UPLOAD_BYTES);
            if (rawFilename == null || rawFilename.isBlank()) {
                sendJson(ex, 400, DashboardJsonSerializer.errorJson("Missing X-Filename header or filename query parameter."));
                return;
            }
            StagedFileInfo saved = service.saveUploadedFile(rawFilename, bodyBytes);
            sendJson(ex, 200, "{ \"uploaded\": true, \"name\": "
                    + DashboardJsonSerializer.jsonString(saved.name())
                    + ", \"sizeBytes\": " + saved.sizeBytes()
                    + ", \"uploadDirectory\": " + DashboardJsonSerializer.jsonString(service.getUploadDirectory().toString())
                    + " }");
        } catch (IllegalArgumentException e) {
            sendJson(ex, 400, DashboardJsonSerializer.errorJson(e.getMessage()));
        } catch (Exception e) {
            sendJson(ex, 500, DashboardJsonSerializer.errorJson("Upload failed: " + e.getMessage()));
        }
    }

    private void handleClearUploads(HttpExchange ex) throws IOException {
        if (!requireMethod(ex, "POST")) {
            return;
        }
        int deleted = service.clearUploadedFiles();
        sendJson(ex, 200, "{ \"cleared\": true, \"deletedCount\": " + deleted + " }");
    }

    private void handleHashVerify(HttpExchange ex) throws IOException {
        if (!requireMethod(ex, "GET")) {
            return;
        }
        Map<String, String> query = parseQueryParams(ex.getRequestURI().getRawQuery());
        String sha = query.getOrDefault("sha256", "").trim().toLowerCase();
        var report = service.getLatestReport();
        if (report == null) {
            sendJson(ex, 200, "{ \"hasData\": false, \"matched\": false, \"matches\": [] }");
            return;
        }
        if (sha.isBlank()) {
            sendJson(ex, 400, DashboardJsonSerializer.errorJson("Query parameter sha256 is required."));
            return;
        }
        List<String> matchedPaths = report.baseline().records().stream()
                .filter(r -> r.sha256().toLowerCase().equals(sha) || r.sha256().toLowerCase().startsWith(sha))
                .map(r -> DashboardJsonSerializer.jsonString(r.relativePath()))
                .toList();
        sendJson(ex, 200, "{ \"hasData\": true, \"query\": "
                + DashboardJsonSerializer.jsonString(sha)
                + ", \"matched\": " + (!matchedPaths.isEmpty())
                + ", \"matches\": [" + String.join(", ", matchedPaths) + "] }");
    }

    private void handleReportRead(HttpExchange ex, boolean asDownload) throws IOException {
        if (!requireMethod(ex, "GET")) {
            return;
        }
        Map<String, String> query = parseQueryParams(ex.getRequestURI().getRawQuery());
        String fileName = query.get("file");
        Path reportFile = service.resolveSafeReportFile(fileName);
        if (reportFile == null) {
            sendJson(ex, 404, DashboardJsonSerializer.errorJson("Report file not found: " + fileName));
            return;
        }

        byte[] content = Files.readAllBytes(reportFile);
        Headers headers = ex.getResponseHeaders();
        headers.set("Content-Type", contentTypeFor(fileName));
        if (asDownload) {
            headers.set("Content-Disposition", "attachment; filename=\"" + fileName + "\"");
        }
        headers.set("Cache-Control", "no-store");
        ex.sendResponseHeaders(200, content.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(content);
        }
    }

    private void handleStaticAsset(HttpExchange ex) throws IOException {
        if (!requireMethod(ex, "GET")) {
            return;
        }
        String rawPath = ex.getRequestURI().getPath();
        String relative = ("/".equals(rawPath) || rawPath == null || rawPath.isBlank())
                ? "index.html"
                : rawPath.substring(1);

        if (relative.contains("..")) {
            sendText(ex, 403, "Forbidden", "text/plain; charset=UTF-8");
            return;
        }

        Path asset = webRoot.resolve(relative).normalize();
        if (asset.startsWith(webRoot) && Files.isRegularFile(asset)) {
            byte[] bytes = Files.readAllBytes(asset);
            Headers headers = ex.getResponseHeaders();
            headers.set("Content-Type", contentTypeFor(relative));
            headers.set("Cache-Control", "no-store");
            ex.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(bytes);
            }
            return;
        }

        String resourcePath = "/web/" + relative;
        try (InputStream in = DashboardServer.class.getResourceAsStream(resourcePath)) {
            if (in == null) {
                sendText(ex, 404, "Not Found: " + relative, "text/plain; charset=UTF-8");
                return;
            }
            byte[] bytes = in.readAllBytes();
            Headers headers = ex.getResponseHeaders();
            headers.set("Content-Type", contentTypeFor(relative));
            headers.set("Cache-Control", "no-store");
            ex.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(bytes);
            }
        }
    }

    private static Path resolveWebRoot(Path provided) {
        if (provided != null && Files.isDirectory(provided)) {
            return provided.toAbsolutePath().normalize();
        }
        List<Path> candidates = List.of(
                Path.of("out", "main", "web"),
                Path.of("src", "main", "resources", "web")
        );
        for (Path candidate : candidates) {
            Path abs = candidate.toAbsolutePath().normalize();
            if (Files.isDirectory(abs)) {
                return abs;
            }
        }
        return Path.of("src", "main", "resources", "web").toAbsolutePath().normalize();
    }

    private static boolean requireMethod(HttpExchange ex, String expected) throws IOException {
        if (expected.equalsIgnoreCase(ex.getRequestMethod())) {
            return true;
        }
        sendJson(ex, 405, DashboardJsonSerializer.errorJson("Method not allowed: " + ex.getRequestMethod()));
        return false;
    }

    private static void sendJson(HttpExchange ex, int statusCode, String json) throws IOException {
        sendText(ex, statusCode, json, "application/json; charset=UTF-8");
    }

    private static void sendText(HttpExchange ex, int statusCode, String body, String contentType) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        Headers headers = ex.getResponseHeaders();
        headers.set("Content-Type", contentType);
        headers.set("Cache-Control", "no-store");
        ex.sendResponseHeaders(statusCode, bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static String readBodyUtf8(HttpExchange ex) throws IOException {
        return new String(readBodyBytes(ex, 1024 * 1024), StandardCharsets.UTF_8);
    }

    private static byte[] readBodyBytes(HttpExchange ex, int maxBytes) throws IOException {
        try (InputStream in = ex.getRequestBody()) {
            byte[] data = in.readNBytes(maxBytes + 1);
            if (data.length > maxBytes) {
                throw new IllegalArgumentException("Payload exceeds limit of " + maxBytes + " bytes");
            }
            return data;
        }
    }

    private static Map<String, String> parseQueryParams(String rawQuery) {
        Map<String, String> params = new LinkedHashMap<>();
        if (rawQuery == null || rawQuery.isBlank()) {
            return params;
        }
        for (String pair : rawQuery.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                String k = URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8);
                String v = URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
                params.put(k, v);
            }
        }
        return params;
    }

    private static String contentTypeFor(String name) {
        String lower = name.toLowerCase();
        if (lower.endsWith(".html")) return "text/html; charset=UTF-8";
        if (lower.endsWith(".css")) return "text/css; charset=UTF-8";
        if (lower.endsWith(".js")) return "application/javascript; charset=UTF-8";
        if (lower.endsWith(".json")) return "application/json; charset=UTF-8";
        if (lower.endsWith(".svg")) return "image/svg+xml";
        if (lower.endsWith(".csv")) return "text/csv; charset=UTF-8";
        if (lower.endsWith(".md")) return "text/markdown; charset=UTF-8";
        if (lower.endsWith(".pdf")) return "application/pdf";
        return "application/octet-stream";
    }

    private static int parseIntOrDefault(String value, int def) {
        if (value == null || value.isBlank()) {
            return def;
        }
        return Integer.parseInt(value.trim());
    }

    private static boolean parseBooleanOrDefault(String value, boolean def) {
        if (value == null || value.isBlank()) {
            return def;
        }
        return Boolean.parseBoolean(value.trim());
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
