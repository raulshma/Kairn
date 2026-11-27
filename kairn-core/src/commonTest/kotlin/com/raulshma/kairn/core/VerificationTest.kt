package com.raulshma.kairn.core

import com.raulshma.kairn.testing.testRelease
import com.raulshma.kairn.testing.testStoredArtifact
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VerificationTest {
  @Test fun missingDigestFailsClosed() {
    val release = testRelease(digest = null)
    val failure = assertFailsWith<UpdateFailure.VerificationFailed> { ArtifactVerifier.verify(testStoredArtifact(release), release.assets.single()) }
    assertEquals(VerificationFailureReason.MISSING_DIGEST, failure.reason)
  }

  @Test fun invalidMismatchedAndWrongSizeFail() {
    val release = testRelease()
    val stored = testStoredArtifact(release)
    val asset = release.assets.single()
    assertEquals(VerificationFailureReason.INVALID_DIGEST, assertFailsWith<UpdateFailure.VerificationFailed> { ArtifactVerifier.verify(stored, asset.copy(digest = "xyz")) }.reason)
    assertEquals(VerificationFailureReason.DIGEST_MISMATCH, assertFailsWith<UpdateFailure.VerificationFailed> { ArtifactVerifier.verify(stored.copy(digest = "b".repeat(64)), asset) }.reason)
    assertEquals(VerificationFailureReason.SIZE_MISMATCH, assertFailsWith<UpdateFailure.VerificationFailed> { ArtifactVerifier.verify(stored.copy(sizeBytes = 5), asset) }.reason)
  }

  @Test fun digestParsingAndConstantTimeComparison() {
    assertEquals(32, ArtifactVerifier.decodeDigest("sha256:" + "a".repeat(64))?.size)
    assertEquals(32, ArtifactVerifier.decodeDigest("A".repeat(64))?.size)
    assertTrue(ArtifactVerifier.constantTimeEquals(byteArrayOf(1, 2), byteArrayOf(1, 2)))
    assertFalse(ArtifactVerifier.constantTimeEquals(byteArrayOf(1, 2), byteArrayOf(1, 3)))
  }

  @Test fun httpsValidatorRejectsUnsafeUrls() {
    val validator = HttpsHostValidator(setOf("github.com", "objects.githubusercontent.com"))
    assertTrue(validator.isAllowed("https://github.com/example/release.apk"))
    assertTrue(validator.isAllowed("https://objects.githubusercontent.com:443/object"))
    assertFalse(validator.isAllowed("http://github.com/example/release.apk"))
    assertFalse(validator.isAllowed("https://github.com@evil.example/release.apk"))
    assertFalse(validator.isAllowed("https://evil.example/github.com/release.apk"))
    assertFalse(validator.isAllowed("https://github.com.evil.example/release.apk"))
  }
}
