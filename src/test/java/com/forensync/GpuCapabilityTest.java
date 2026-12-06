package com.forensync;

import com.forensync.gpu.GpuCapabilityDetector;

public class GpuCapabilityTest {

    @TestRunner.TestCase
    public void detectsGpuCapabilitiesWithoutCrashing() {
        GpuCapabilityDetector.GpuStatus status =
                GpuCapabilityDetector.detect();

        Assertions.assertTrue(status != null,
                "GPU status must not be null");

        Assertions.assertTrue(status.message() != null
                        && !status.message().isBlank(),
                "GPU status message must be available");
    }
}
