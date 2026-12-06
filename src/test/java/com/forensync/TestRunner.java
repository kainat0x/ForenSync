package com.forensync;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * Zero-dependency test runner discovering and executing @TestCase methods across ForenSync test suites.
 */
public final class TestRunner {

    @Retention(RetentionPolicy.RUNTIME)
    public @interface TestCase {
    }

    private TestRunner() {
    }

    public static void main(String[] args) {
        List<Class<?>> suites = List.of(
                FileHasherTest.class, IntegrityVerifierTest.class, GpuCapabilityTest.class,
                MetadataReaderTest.class,
                KeywordSearcherTest.class,
                EvidenceTaskQueueTest.class,
                MergeSortTest.class,
                EngineEquivalenceTest.class,
                PerformanceComparatorTest.class,
                ReportExporterTest.class,
                DashboardServerTest.class
        );

        int passed = 0;
        int failed = 0;
        List<String> failures = new ArrayList<>();
        long startNanos = System.nanoTime();

        System.out.println("============================================================");
        System.out.println("  ForenSync Automated Test Suite");
        System.out.println("============================================================");

        for (Class<?> suite : suites) {
            System.out.println("\n[" + suite.getSimpleName() + "]");
            for (Method method : suite.getDeclaredMethods()) {
                if (!method.isAnnotationPresent(TestCase.class)) {
                    continue;
                }
                long t0 = System.nanoTime();
                try {
                    Object instance = suite.getDeclaredConstructor().newInstance();
                    method.invoke(instance);
                    double ms = (System.nanoTime() - t0) / 1_000_000.0;
                    System.out.printf("  PASS  %-42s (%.2f ms)%n", method.getName(), ms);
                    passed++;
                } catch (InvocationTargetException e) {
                    Throwable cause = e.getCause() != null ? e.getCause() : e;
                    System.out.printf("  FAIL  %-42s -> %s%n", method.getName(), cause.getMessage());
                    failures.add(suite.getSimpleName() + "#" + method.getName() + ": " + cause);
                    failed++;
                } catch (Throwable t) {
                    System.out.printf("  FAIL  %-42s -> %s%n", method.getName(), t.getMessage());
                    failures.add(suite.getSimpleName() + "#" + method.getName() + ": " + t);
                    failed++;
                }
            }
        }

        double totalMs = (System.nanoTime() - startNanos) / 1_000_000.0;
        System.out.println("\n------------------------------------------------------------");
        System.out.printf("Tests run: %d | Passed: %d | Failed: %d | Duration: %.2f ms%n",
                passed + failed, passed, failed, totalMs);
        if (!failures.isEmpty()) {
            System.out.println("\nFailure Details:");
            for (String f : failures) {
                System.out.println("  - " + f);
            }
            System.exit(1);
        }
        System.out.println("ALL TESTS PASSED.");
    }
}


