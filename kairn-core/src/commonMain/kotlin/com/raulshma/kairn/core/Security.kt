package com.raulshma.kairn.core

import kotlin.time.Duration

data class SecurityConfig(
  val maxMetadataBytes: Long = 2L * 1024 * 1024,
  val maxArtifactBytes: Long = 512L * 1024 * 1024,
  val storageMargin: Double = 2.5,
  val allowedDownloadHosts: Set<String> = setOf(
    "github.com",
    "api.github.com",
    "objects.githubusercontent.com",
    "release-assets.githubusercontent.com",
  ),
) {
  init {
    require(maxMetadataBytes in 1..10L * 1024 * 1024)
    require(maxArtifactBytes > 0)
    require(storageMargin >= 1.0)
  }
}

data class UpdateKitConfig(
  val environment: UpdateEnvironment,
  val source: ReleaseSource,
  val http: HttpTransport,
  val storage: UpdateStorage,
  val platform: UpdatePlatform,
  val downloader: ArtifactDownloader,
  val artifactStore: ArtifactStore,
  val clock: Clock,
  val policy: UpdatePolicy,
  val assetMatcher: AssetMatcher,
  val policyConfig: PolicyConfig,
  val security: SecurityConfig,
  val urlValidator: UrlValidator,
  val validatorTag: String,
  val disabledReason: DisabledReason? = null,
)
