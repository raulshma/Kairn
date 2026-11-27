package com.raulshma.kairn.source.github

import com.raulshma.kairn.core.ReleaseInfo
import com.raulshma.kairn.core.StorageKeys
import com.raulshma.kairn.core.UpdateStorage
import kotlin.time.Instant
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** A validated, enriched release page. Validators belong to the page, not to the aggregate result. */
@Serializable
data class GitHubCachedPage(
  val page: Int,
  val releases: List<ReleaseInfo>,
  val rawCount: Int,
  val hasNext: Boolean,
  val etag: String? = null,
  val lastModified: String? = null,
)

@Serializable
data class GitHubCachedReleases(
  val cacheKey: String,
  val etag: String? = null,
  val lastModified: String? = null,
  val rateLimitRemaining: Long? = null,
  val rateLimitResetAt: Instant? = null,
  val pages: List<GitHubCachedPage> = emptyList(),
) {
  val releases: List<ReleaseInfo> get() = pages.flatMap(GitHubCachedPage::releases)
}

interface GitHubMetadataCache {
  suspend fun load(key: String): GitHubCachedReleases?
  suspend fun save(key: String, entry: GitHubCachedReleases)
  suspend fun remove(key: String) = Unit
}

internal class UpdateStorageGitHubMetadataCache(
  private val storage: UpdateStorage,
  private val maxMetadataBytes: Long,
  private val maxPages: Int,
) : GitHubMetadataCache {
  private val json = Json { ignoreUnknownKeys = true }
  private val maxCacheBytes = maxMetadataBytes * maxPages

  override suspend fun load(key: String): GitHubCachedReleases? {
    val snapshot = storage.read()
    val encoded = snapshot[StorageKeys.GITHUB_CACHE] ?: return null
    if (encoded.encodeToByteArray().size.toLong() > maxCacheBytes) return null
    val entry = try {
      json.decodeFromString<GitHubCachedReleases>(encoded)
    } catch (_: Exception) {
      return null
    }
    if (entry.cacheKey != key) return null
    // Keep the dedicated validator keys authoritative, including when a cache writer was interrupted.
    return entry.copy(
      etag = snapshot[StorageKeys.GITHUB_ETAG],
      lastModified = snapshot[StorageKeys.GITHUB_LAST_MODIFIED],
      pages = entry.pages.map { page ->
        if (page.page == 1) {
          page.copy(
            etag = snapshot[StorageKeys.GITHUB_ETAG],
            lastModified = snapshot[StorageKeys.GITHUB_LAST_MODIFIED],
          )
        } else {
          page
        }
      },
    )
  }

  override suspend fun save(key: String, entry: GitHubCachedReleases) {
    val encoded = json.encodeToString(entry.copy(cacheKey = key))
    if (encoded.encodeToByteArray().size.toLong() > maxCacheBytes) {
      remove(key)
      return
    }
    storage.transaction { snapshot ->
      snapshot
        .with(StorageKeys.GITHUB_CACHE, encoded)
        .with(StorageKeys.GITHUB_ETAG, entry.etag)
        .with(StorageKeys.GITHUB_LAST_MODIFIED, entry.lastModified) to Unit
    }
  }

  override suspend fun remove(key: String) {
    storage.transaction { snapshot ->
      snapshot
        .with(StorageKeys.GITHUB_CACHE, null)
        .with(StorageKeys.GITHUB_ETAG, null)
        .with(StorageKeys.GITHUB_LAST_MODIFIED, null) to Unit
    }
  }
}

