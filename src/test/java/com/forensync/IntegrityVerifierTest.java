package com.forensync;

import com.forensync.TestRunner.TestCase;
import com.forensync.core.FileHasher;
import com.forensync.core.IntegrityVerifier;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

public final class IntegrityVerifierTest {

    @TestCase
    public void verifiesUnchangedEvidence() throws Exception {
        Path file = Files.createTempFile("evidence", ".txt");
        try {
            Files.writeString(file, "Original evidence");
            String originalHash = FileHasher.sha256(file);

            IntegrityVerifier.VerificationResult result =
                    IntegrityVerifier.verify(file, originalHash);

            Assertions.assertEquals(
                    IntegrityVerifier.Status.VERIFIED,
                    result.status(),
                    "Unchanged evidence should be verified"
            );
            Assertions.assertTrue(result.isVerified(), "Verification should return true");
        } finally {
            Files.deleteIfExists(file);
        }
    }

    @TestCase
    public void detectsModifiedEvidence() throws Exception {
        Path file = Files.createTempFile("evidence", ".txt");
        try {
            Files.writeString(file, "Original evidence");
            String originalHash = FileHasher.sha256(file);

            Files.writeString(file, "Modified evidence");

            IntegrityVerifier.VerificationResult result =
                    IntegrityVerifier.verify(file, originalHash);

            Assertions.assertEquals(
                    IntegrityVerifier.Status.COMPROMISED,
                    result.status(),
                    "Modified evidence should be detected"
            );
            Assertions.assertFalse(result.isVerified(), "Modified evidence must not be verified");
        } finally {
            Files.deleteIfExists(file);
        }
    }

    @TestCase
    public void detectsMissingEvidence() throws Exception {
        Path file = Files.createTempFile("evidence", ".txt");
        Files.deleteIfExists(file);

        String validHash = FileHasher.sha256(
                "Original evidence".getBytes(StandardCharsets.UTF_8)
        );

        IntegrityVerifier.VerificationResult result =
                IntegrityVerifier.verify(file, validHash);

        Assertions.assertEquals(
                IntegrityVerifier.Status.MISSING,
                result.status(),
                "Missing evidence should be detected"
        );
    }

    @TestCase
    public void rejectsInvalidOriginalHash() throws Exception {
        Path file = Files.createTempFile("evidence", ".txt");
        try {
            Files.writeString(file, "Original evidence");

            IntegrityVerifier.VerificationResult result =
                    IntegrityVerifier.verify(file, "invalid-hash");

            Assertions.assertEquals(
                    IntegrityVerifier.Status.INVALID_REFERENCE,
                    result.status(),
                    "Invalid original hash should be rejected"
            );
        } finally {
            Files.deleteIfExists(file);
        }
    }
}
