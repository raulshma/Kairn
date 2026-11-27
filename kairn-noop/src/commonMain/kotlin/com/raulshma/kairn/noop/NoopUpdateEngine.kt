package com.raulshma.kairn.noop

import com.raulshma.kairn.core.AppVersion
import com.raulshma.kairn.core.ArtifactDownloader
import com.raulshma.kairn.core.ArtifactSession
import com.raulshma.kairn.core.ArtifactStore
import com.raulshma.kairn.core.DownloadProgress
import com.raulshma.kairn.core.DownloadRequest
import com.raulshma.kairn.core.DisabledReason
import com.raulshma.kairn.core.HttpRequest
import com.raulshma.kairn.core.HttpResponse
import com.raulshma.kairn.core.HttpTransport
import com.raulshma.kairn.core.ReleaseAsset
import com.raulshma.kairn.core.ReleaseChannel
import com.raulshma.kairn.core.ReleaseInfo
import com.raulshma.kairn.core.ReleaseSource
import com.raulshma.kairn.core.StoredArtifact
import com.raulshma.kairn.core.UpdateController
import com.raulshma.kairn.core.UpdateFailure
import com.raulshma.kairn.core.UpdateKit
import com.raulshma.kairn.core.UpdateStorage

object NoopUpdateEngine {
  fun create(
    currentVersion: AppVersion,
    storage: UpdateStorage,
    disabledReason: DisabledReason = DisabledReason.DISTRIBUTION_MANAGED,
  ): UpdateController = UpdateKit.create {
    this.currentVersion = currentVersion
    this.installationId = "distribution-managed"
    this.source = EmptyReleaseSource
    this.http = DisabledHttpTransport
    this.storage = storage
    this.platform = NoopUpdatePlatform(disabledReason)
    this.downloader = DisabledArtifactDownloader
    this.artifactStore = EmptyArtifactStore
    this.disabledReason = disabledReason
    this.validatorTag = "kairn-noop"
  }
}

private object EmptyReleaseSource : ReleaseSource {
  override suspend fun fetch(channel: ReleaseChannel): List<ReleaseInfo> = emptyList()
}

private object DisabledHttpTransport : HttpTransport {
  override suspend fun execute(request: HttpRequest): HttpResponse =
    throw UpdateFailure.InvalidConfiguration("Network updates are disabled")
}

private object DisabledArtifactDownloader : ArtifactDownloader {
  override suspend fun download(request: DownloadRequest, onProgress: (DownloadProgress) -> Unit): StoredArtifact =
    throw UpdateFailure.InvalidConfiguration("Artifact downloads are disabled")
}

private object EmptyArtifactStore : ArtifactStore {
  override suspend fun availableBytes(): Long = 0L
  override suspend fun begin(asset: ReleaseAsset, expectedSize: Long, validatorTag: String): ArtifactSession =
    throw UpdateFailure.InvalidConfiguration("Artifact storage is disabled")
  override suspend fun pending(): StoredArtifact? = null
  override suspend fun revalidate(artifact: StoredArtifact) = Unit
  override suspend fun delete(artifact: StoredArtifact) = Unit
  override suspend fun cleanup(currentVersion: AppVersion) = Unit
}
