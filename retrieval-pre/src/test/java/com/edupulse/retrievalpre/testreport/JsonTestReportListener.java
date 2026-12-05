package com.edupulse.retrievalpre.testreport;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Exports the result of every test in this module to {@code target/test-reports/<module>-tests.json}
 * (one file per {@code mvn test} run), so test evidence can be shared or attached without parsing Surefire XML.
 * <p>
 * Registered through {@code META-INF/services/org.junit.platform.launcher.TestExecutionListener}; it has no effect
 * on test outcomes and never fails the build (I/O errors are printed to stderr). The file is self-contained, so
 * other modules can copy this class and the service file as-is.
 *
 * <pre>
 * {
 *   "module": "retrieval-pre", "generatedAt": "...", "durationMs": 4200,
 *   "summary": { "total": 120, "passed": 120, "failed": 0, "aborted": 0, "skipped": 0 },
 *   "tests": [ { "class": "...RrfFusionTest", "method": "documentFoundByEveryQueryWinsOverSingleTopHit",
 *                "displayName": "...", "status": "PASSED", "durationMs": 3, "failure": null } ]
 * }
 * </pre>
 */
public class JsonTestReportListener implements TestExecutionListener {

    static final String OUTPUT_DIR_PROPERTY = "testreport.dir";

    private final Map<String, Long> startTimes = new ConcurrentHashMap<>();
    private final List<Map<String, Object>> results = java.util.Collections.synchronizedList(new ArrayList<>());
    private long planStartedAt;

    @Override
    public void testPlanExecutionStarted(TestPlan testPlan) {
        planStartedAt = System.currentTimeMillis();
        results.clear();
    }

    @Override
    public void executionStarted(TestIdentifier id) {
        if (id.isTest()) {
            startTimes.put(id.getUniqueId(), System.nanoTime());
        }
    }

    @Override
    public void executionSkipped(TestIdentifier id, String reason) {
        if (id.isTest()) {
            results.add(entry(id, "SKIPPED", 0, reason));
        }
    }

    @Override
    public void executionFinished(TestIdentifier id, TestExecutionResult result) {
        if (!id.isTest()) {
            return;
        }
        Long started = startTimes.remove(id.getUniqueId());
        long durationMs = started == null ? 0 : (System.nanoTime() - started) / 1_000_000;
        String status = switch (result.getStatus()) {
            case SUCCESSFUL -> "PASSED";
            case FAILED -> "FAILED";
            case ABORTED -> "ABORTED";
        };
        String failure = result.getThrowable()
                .map(t -> t.getClass().getName() + ": " + t.getMessage())
                .orElse(null);
        results.add(entry(id, status, durationMs, failure));
    }

    @Override
    public void testPlanExecutionFinished(TestPlan testPlan) {
        if (results.isEmpty()) {
            return;
        }
        String module = Path.of(System.getProperty("user.dir")).getFileName().toString();
        Path dir = Path.of(System.getProperty(OUTPUT_DIR_PROPERTY, "target/test-reports"));
        List<Map<String, Object>> tests;
        synchronized (results) {
            tests = new ArrayList<>(results);
        }

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("total", tests.size());
        for (String status : List.of("PASSED", "FAILED", "ABORTED", "SKIPPED")) {
            summary.put(status.toLowerCase(), tests.stream().filter(t -> status.equals(t.get("status"))).count());
        }

        Map<String, Object> report = new LinkedHashMap<>();
        report.put("module", module);
        report.put("generatedAt", Instant.now().toString());
        report.put("durationMs", System.currentTimeMillis() - planStartedAt);
        report.put("summary", summary);
        report.put("tests", tests);

        try {
            Files.createDirectories(dir);
            Path file = dir.resolve(module + "-tests.json");
            JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build()
                    .writeValue(file.toFile(), report);
            System.out.println("[JsonTestReportListener] wrote " + file.toAbsolutePath());
        } catch (IOException | RuntimeException ex) {
            System.err.println("[JsonTestReportListener] could not write JSON test report: " + ex);
        }
    }

    private static Map<String, Object> entry(TestIdentifier id, String status, long durationMs, String failure) {
        Map<String, Object> test = new LinkedHashMap<>();
        id.getSource().filter(MethodSource.class::isInstance).map(MethodSource.class::cast).ifPresentOrElse(
                source -> {
                    test.put("class", source.getClassName());
                    test.put("method", source.getMethodName());
                },
                () -> {
                    test.put("class", null);
                    test.put("method", null);
                });
        test.put("displayName", id.getDisplayName());
        test.put("status", status);
        test.put("durationMs", durationMs);
        test.put("failure", failure);
        return test;
    }
}
