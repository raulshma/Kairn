package com.raulshma.kairn.core

object ArtifactVerifier {
  fun verify(
    artifact: StoredArtifact,
    asset: ReleaseAsset,
    onStage: (VerificationStage) -> Unit = {},
  ) {
    onStage(VerificationStage.SIZE)
    if (asset.sizeBytes <= 0 || artifact.sizeBytes != asset.sizeBytes) {
      throw UpdateFailure.VerificationFailed(VerificationFailureReason.SIZE_MISMATCH)
    }
    onStage(VerificationStage.DIGEST)
    val expected = asset.digest?.let { decodeDigest(it) ?: throw UpdateFailure.VerificationFailed(VerificationFailureReason.INVALID_DIGEST) }
      ?: throw UpdateFailure.VerificationFailed(VerificationFailureReason.MISSING_DIGEST)
    val actual = artifact.digest.let(::decodeDigest)
      ?: throw UpdateFailure.VerificationFailed(VerificationFailureReason.INVALID_DIGEST)
    if (!constantTimeEquals(expected, actual)) {
      throw UpdateFailure.VerificationFailed(VerificationFailureReason.DIGEST_MISMATCH)
    }
  }

  fun decodeDigest(value: String): ByteArray? {
    val hex = value.trim().removePrefix("sha256:").removePrefix("SHA256:")
    if (hex.length != 64 || !hex.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) return null
    return ByteArray(32) { index ->
      val high = hex[index * 2].digitToIntOrNull(16) ?: return null
      val low = hex[index * 2 + 1].digitToIntOrNull(16) ?: return null
      ((high shl 4) or low).toByte()
    }
  }

  fun constantTimeEquals(left: ByteArray, right: ByteArray): Boolean {
    if (left.size != right.size) return false
    var difference = 0
    for (index in left.indices) difference = difference or (left[index].toInt() xor right[index].toInt())
    return difference == 0
  }
}
