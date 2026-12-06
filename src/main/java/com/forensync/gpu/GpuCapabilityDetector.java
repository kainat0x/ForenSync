package com.forensync.gpu;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

/**
 * Detects NVIDIA GPU and CUDA Toolkit availability without external dependencies.
 */
public final class GpuCapabilityDetector {

    public record GpuStatus(
            boolean nvidiaGpuDetected,
            boolean cudaToolkitAvailable,
            String message
    ) {}

    private GpuCapabilityDetector() {}

    public static GpuStatus detect() {
        boolean gpu = commandAvailable("nvidia-smi");
        boolean toolkit = commandAvailable("nvcc");

        String message;
        if (gpu && toolkit) {
            message = "NVIDIA GPU and CUDA Toolkit detected.";
        } else if (gpu) {
            message = "NVIDIA GPU detected, but CUDA Toolkit is unavailable.";
        } else {
            message = "NVIDIA GPU not detected. GPU acceleration is unavailable.";
        }

        return new GpuStatus(gpu, toolkit, message);
    }

    private static boolean commandAvailable(String command) {
        try {
            Process process = new ProcessBuilder(command)
                    .redirectErrorStream(true)
                    .start();

            if (!process.waitFor(3, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return false;
            }

            return process.exitValue() == 0;
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return false;
        }
    }
}
