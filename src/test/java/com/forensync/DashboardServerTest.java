package com.forensync;

import com.forensync.TestRunner.TestCase;
import com.forensync.core.FileHasher;
import com.forensync.web.DashboardServer;
import com.forensync.web.DashboardService;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

public final class DashboardServerTest {

    @TestCase
    public void startsWithZeroFakeDataAndSupportsUploadTriageVerifyAndPdfCsvReports() throws Exception {
        Path tempRoot = Files.createTempDirectory("forensync-web-test");
        Path uploadDir = tempRoot.resolve("uploads");
        Path reportDir = tempRoot.resolve("reports");
        Path sampleDir = tempRoot.resolve("sample");

        try (DashboardService service = new DashboardService(uploadDir, reportDir, sampleDir);
             DashboardServer server = new DashboardServer(0, service, null)) {
            server.start();
            HttpClient client = HttpClient.newHttpClient();
            String base = server.getBaseUrl();

            // 1. Static dashboard UI assets must be served cleanly
            HttpResponse<String> indexResp = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            Assertions.assertEquals(200, indexResp.statusCode(), "GET / status");
            Assertions.assertTrue(indexResp.body().contains("Metadata Analysis"), "Dashboard HTML contains all views");

            HttpResponse<String> cssResp = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/styles.css")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            Assertions.assertEquals(200, cssResp.statusCode(), "GET /styles.css status");

            HttpResponse<String> jsResp = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/app.js")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            Assertions.assertEquals(200, jsResp.statusCode(), "GET /app.js status");

            // 2. Initial state must report hasData=false (no fake statistics)
            HttpResponse<String> initialState = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/state")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            Assertions.assertEquals(200, initialState.statusCode(), "GET /api/state initial status");
            Assertions.assertTrue(initialState.body().contains("\"hasData\": false"),
                    "Initial state must not contain fake data");

            // 2. Upload real evidence files (with path traversal sanitized)
            HttpResponse<String> upload1 = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/evidence/upload"))
                            .header("X-Filename", "../../evil/auth.log")
                            .POST(HttpRequest.BodyPublishers.ofString("2026-12-05 ALERT password leak detected\n"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            Assertions.assertEquals(200, upload1.statusCode(), "Upload sanitized file");
            Assertions.assertTrue(Files.exists(uploadDir.resolve("auth.log")),
                    "Uploaded file must stay inside uploadDir using sanitized basename");

            HttpResponse<String> upload2 = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/evidence/upload"))
                            .header("X-Filename", "artifact.png")
                            .POST(HttpRequest.BodyPublishers.ofByteArray(
                                    new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A}))
                            .build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            Assertions.assertEquals(200, upload2.statusCode(), "Upload PNG artifact");

            // 3. Trigger triage + benchmark run via POST /api/run
            String runBody = """
                    {
                      "caseId": "WEB-TEST-01",
                      "examiner": "qa-analyst",
                      "keywords": "password,ransom",
                      "threads": 2,
                      "runs": 1,
                      "warmup": false
                    }
                    """;
            HttpResponse<String> runResp = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/run"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(runBody))
                            .build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            Assertions.assertEquals(202, runResp.statusCode(), "POST /api/run accepted");

            boolean completed = false;
            for (int i = 0; i < 60; i++) {
                HttpResponse<String> statusResp = client.send(
                        HttpRequest.newBuilder(URI.create(base + "/api/status")).GET().build(),
                        HttpResponse.BodyHandlers.ofString()
                );
                if (statusResp.body().contains("\"running\": false") && statusResp.body().contains("\"COMPLETED\"")) {
                    completed = true;
                    break;
                }
                Thread.sleep(100);
            }
            Assertions.assertTrue(completed, "Async triage run must reach COMPLETED status");

            // 4. Verify populated /api/state contains real metrics, hashes, keywords, timeline, and benchmarks
            HttpResponse<String> stateResp = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/state")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            String stateJson = stateResp.body();
            Assertions.assertTrue(stateJson.contains("\"hasData\": true"), "State has real data after run");
            Assertions.assertTrue(stateJson.contains("\"totalEvidenceFiles\": 2"), "Real file count is 2");
            Assertions.assertTrue(stateJson.contains("\"totalKeywordHits\": 1"), "Real keyword hit count is 1");
            Assertions.assertTrue(stateJson.contains("\"case-report.pdf\""), "PDF report listed");
            Assertions.assertTrue(stateJson.contains("\"evidence-inventory.csv\""), "CSV report listed");

            // 5. Verify /api/hash/verify endpoint
            String expectedAuthShaPrefix = FileHasher.sha256(
                    "2026-12-05 ALERT password leak detected\n".getBytes(StandardCharsets.UTF_8)
            ).substring(0, 16);
            HttpResponse<String> verifyResp = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/hash/verify?sha256=" + expectedAuthShaPrefix)).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            Assertions.assertEquals(200, verifyResp.statusCode(), "GET /api/hash/verify status");
            Assertions.assertTrue(verifyResp.body().contains("\"matched\": true"), "Hash verify matches uploaded auth.log");
            Assertions.assertTrue(verifyResp.body().contains("auth.log"), "Hash verify returns auth.log path");

            // 6. Verify PDF & CSV downloads return valid non-empty responses
            HttpResponse<byte[]> pdfResp = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/reports/download?file=case-report.pdf")).GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray()
            );
            Assertions.assertEquals(200, pdfResp.statusCode(), "PDF download status");
            String pdfHeader = new String(pdfResp.body(), 0, 5, StandardCharsets.ISO_8859_1);
            Assertions.assertEquals("%PDF-", pdfHeader, "Downloaded file must have valid %PDF- header");

            HttpResponse<String> csvResp = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/reports/download?file=evidence-inventory.csv")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            Assertions.assertEquals(200, csvResp.statusCode(), "CSV download status");
            Assertions.assertTrue(csvResp.body().contains("auth.log"), "CSV contains auth.log");

            // 7. Verify path traversal and invalid upload rejected safely
            HttpResponse<String> badReport = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/reports/download?file=../Main.java")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            Assertions.assertEquals(404, badReport.statusCode(), "Disallowed report filename must return 404");

            HttpResponse<String> badUpload = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/evidence/upload"))
                            .header("X-Filename", "..")
                            .POST(HttpRequest.BodyPublishers.ofString("bad"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            Assertions.assertEquals(400, badUpload.statusCode(), "Invalid dot filename must return 400");
        } finally {
            EngineEquivalenceTest.deleteRecursively(tempRoot);
        }
    }
}
