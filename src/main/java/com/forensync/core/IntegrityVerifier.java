package com.forensync.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.Objects;

/**
 * Verifies evidence integrity by comparing its current SHA-256 hash
 * with the originally recorded hash.
 */
public final class IntegrityVerifier {

    public enum Status {
        VERIFIED,
        COMPROMISED,
        MISSING,
        INVALID_REFERENCE,
        ERROR
    }

    public record VerificationResult(
            Status status,
            String expectedHash,
            String actualHash,
            String message
    ) {
        public boolean isVerified() {
            return status == Status.VERIFIED;
        }
    }

    private IntegrityVerifier() {
    }

    public static VerificationResult verify(Path file, String originalHash) {

        if (originalHash == null
                || !originalHash.matches("(?i)[0-9a-f]{64}")) {
            return new VerificationResult(
                    Status.INVALID_REFERENCE,
                    originalHash,
                    null,
                    "Original SHA-256 reference is invalid."
            );
        }

        Objects.requireNonNull(file, "Evidence file path cannot be null");

        String expected = originalHash.toLowerCase(Locale.ROOT);

        if (!Files.isRegularFile(file)) {
            return new VerificationResult(
                    Status.MISSING,
                    expected,
                    null,
                    "Evidence file is missing or is not a regular file."
            );
        }

        try {
            String actual = FileHasher.sha256(file);

            boolean matches = MessageDigest.isEqual(
                    expected.getBytes(StandardCharsets.US_ASCII),
                    actual.getBytes(StandardCharsets.US_ASCII)
            );

            if (matches) {
                return new VerificationResult(
                        Status.VERIFIED,
                        expected,
                        actual,
                        "Evidence integrity verified. Hashes match."
                );
            }

            return new VerificationResult(
                    Status.COMPROMISED,
                    expected,
                    actual,
                    "Evidence integrity compromised. Hashes do not match."
            );

        } catch (IOException e) {
            return new VerificationResult(
                    Status.ERROR,
                    expected,
                    null,
                    "Unable to verify evidence: " + e.getMessage()
            );
        }
    }
}
