package com.raulshma.kairn.source.github

import com.raulshma.kairn.core.AppVersion
import com.raulshma.kairn.core.ChannelFilter
import com.raulshma.kairn.core.ChannelMatching
import com.raulshma.kairn.core.ChannelSelector
import com.raulshma.kairn.core.Clock
import com.raulshma.kairn.core.HttpRequest
import com.raulshma.kairn.core.HttpResponse
import com.raulshma.kairn.core.HttpTransport
import com.raulshma.kairn.core.ReleaseAsset
import com.raulshma.kairn.core.ReleaseChannel
import com.raulshma.kairn.core.ReleaseInfo
import com.raulshma.kairn.core.ReleaseSource
import com.raulshma.kairn.core.SecurityConfig
import com.raulshma.kairn.core.UpdateFailure
import com.raulshma.kairn.core.UpdateStorage
import com.raulshma.kairn.core.VerificationFailureReason
import com.raulshma.kairn.core.normalizeTag
import kotlin.time.Duration
import kotlin.time.Instant
import kotlin.time.Duration.Companion.seconds

private const val HARD_MAX_PAGES = 20
private const val MAX_HEADER_LENGTH = 4096
private val GLOBAL_CHECKSUM_NAMES = listOf("SHA256SUMS", "SHA256SUMS.txt", "checksums.txt")
private val PER_ASSET_CHECKSUM_SUFFIXES = listOf(".sha256", ".sha256sum", ".checksum")

data class GitHubReleaseConfig(
  val apiBaseUrl: String = "https://api.github.com",
  val allowedApiHosts: Set<String> = setOf("api.github.com"),
  val perPage: Int = 100,
  val maxPages: Int = 10,
  val userAgent: String = "Kairn-Update",
  val accessToken: String? = null,
  /** Legacy shorthand: regex over the normalized version, overriding the default channel rule. */
  val channelPattern: String? = null,
  /** Per-channel declarative rules, applied while reading releases. */
  val channelSelectors: Map<ReleaseChannel, ChannelSelector> = emptyMap(),
  /** Programmatic override evaluated before every other channel rule. */
  val channelFilter: ChannelFilter? = null,
) {
  init {
    require(perPage in 1..100) { "perPage must be in 1..100" }
    require(maxPages in 1..HARD_MAX_PAGES) { "maxPages must be in 1..$HARD_MAX_PAGES" }
    require(allowedApiHosts.isNotEmpty() && allowedApiHosts.all { it.isNotBlank() && !it.contains('/') && !it.contains('@') }) {
      "allowedApiHosts must contain hostnames"
    }
    require(userAgent.isNotBlank() && userAgent.none { it == '\r' || it == '\n' }) { "Invalid userAgent" }
    require(accessToken == null || (accessToken.isNotBlank() && accessToken.none { it == '\r' || it == '\n' })) {
      "Invalid accessToken"
    }
    val pattern = channelPattern
    if (pattern != null) {
      require(runCatching { Regex(pattern) }.isSuccess) { "Invalid channelPattern: $pattern" }
    }
  }
}

/**
 * Fills caller-owned GitHub repositories through the strict HttpTransport port. The transport must
 * validate every redirect; this source validates both the requested URL and the transport's final URL.
 */
class GitHubReleaseSource internal constructor(
  private val owner: String,
  private val repository: String,
  private val http: HttpTransport,
  private val security: SecurityConfig,
  private val config: GitHubReleaseConfig,
  private val clock: Clock,
  metadataCache: GitHubMetadataCache?,
  storage: UpdateStorage?,
  private val allowLoopbackForTests: Boolean,
) : ReleaseSource {
  constructor(
    owner: String,
    repository: String,
    http: HttpTransport,
    security: SecurityConfig = SecurityConfig(),
    config: GitHubReleaseConfig = GitHubReleaseConfig(),
    clock: Clock = Clock { kotlin.time.Clock.System.now() },
    metadataCache: GitHubMetadataCache? = null,
    storage: UpdateStorage? = null,
  ) : this(
    owner = owner,
    repository = repository,
    http = http,
    security = security,
    config = config,
    clock = clock,
    metadataCache = metadataCache,
    storage = storage,
    allowLoopbackForTests = false,
  )

  private val api = validateApiBaseUrl(config.apiBaseUrl)
  private val cache: GitHubMetadataCache? = metadataCache ?: storage?.let {
    UpdateStorageGitHubMetadataCache(it, security.maxMetadataBytes, config.maxPages)
  }
  private val headers = buildMap {
    put("Accept", "application/vnd.github+json")
    put("X-GitHub-Api-Version", "2022-11-28")
    put("User-Agent", config.userAgent)
    config.accessToken?.let { put("Authorization", "Bearer $it") }
  }
  private val downloadHeaders = buildMap {
    put("Accept", "text/plain")
    put("User-Agent", config.userAgent)
  }

  private val allowedDownloadHosts = security.allowedDownloadHosts.map { normalizeHost(it) }.toSet()

  init {
    if (!isSafePathSegment(owner) || !isSafePathSegment(repository)) {
      throw UpdateFailure.InvalidConfiguration("owner and repository must be single GitHub path segments")
    }
  }

  override suspend fun fetch(channel: ReleaseChannel): List<ReleaseInfo> {
    val key = cacheKey(channel)
    val cached = loadValidCache(key, channel)
    return if (channel == ReleaseChannel.STABLE) fetchLatest(key, cached) else fetchPages(key, cached, channel)
  }

  private suspend fun fetchLatest(key: String, cached: GitHubCachedReleases?): List<ReleaseInfo> {
    val cachedPage = cached?.pages?.singleOrNull()
    val request = HttpRequest(
      url = "${api.canonical}/repos/$owner/$repository/releases/latest",
      headers = headers + validators(cachedPage),
    )
    http.execute(request).use { response ->
      validateResponseUrl(response, apiOnly = true)
      return when (response.statusCode) {
        200 -> {
          val parsed = parseMetadata(response, ::parseGitHubLatest)
          val releases = enrich(parsed.releases.filter { matchesChannel(it.release, ReleaseChannel.STABLE) })
          val page = GitHubCachedPage(
            page = 1,
            releases = releases,
            rawCount = parsed.rawCount,
            hasNext = false,
            etag = validHeader(response, "ETag"),
            lastModified = validHeader(response, "Last-Modified"),
          )
          saveCache(key, listOf(page), rateLimit(response.headers), cached)
          releases
        }
        304 -> {
          val usable = requireUsable304(cachedPage)
          val page = usable.copy(
            etag = validHeader(response, "ETag") ?: usable.etag,
            lastModified = validHeader(response, "Last-Modified") ?: usable.lastModified,
          )
          saveCache(key, listOf(page), rateLimit(response.headers), cached)
          page.releases
        }
        404 -> {
          cache?.remove(key)
          emptyList()
        }
        else -> throw httpFailure(response)
      }
    }
  }

  private suspend fun fetchPages(
    key: String,
    cached: GitHubCachedReleases?,
    channel: ReleaseChannel,
  ): List<ReleaseInfo> {
    val pages = mutableListOf<GitHubCachedPage>()
    var cachedPagesStillUsable = true
    var latestRate: Pair<Long?, Instant?>? = null
    for (pageNumber in 1..config.maxPages) {
      val cachedPage = if (cachedPagesStillUsable) cached?.pages?.getOrNull(pageNumber - 1) else null
      val request = HttpRequest(
        url = "${api.canonical}/repos/$owner/$repository/releases?per_page=${config.perPage}&page=$pageNumber",
        headers = headers + validators(cachedPage),
      )
      val (page, changed) = http.execute(request).use { response ->
        validateResponseUrl(response, apiOnly = true)
        latestRate = rateLimit(response.headers)
        when (response.statusCode) {
          200 -> {
            val parsed = parseMetadata(response, ::parseGitHubReleasePage)
            val releases = enrich(parsed.releases.filter { matchesChannel(it.release, channel) })
            GitHubCachedPage(
              page = pageNumber,
              releases = releases,
              rawCount = parsed.rawCount,
              hasNext = hasNextPage(response),
              etag = validHeader(response, "ETag"),
              lastModified = validHeader(response, "Last-Modified"),
            ) to true
          }
          304 -> {
            val usable = requireUsable304(cachedPage)
            usable.copy(
              etag = validHeader(response, "ETag") ?: usable.etag,
              lastModified = validHeader(response, "Last-Modified") ?: usable.lastModified,
            ) to false
          }
          404 -> if (pageNumber == 1) {
            cache?.remove(key)
            return emptyList()
          } else {
            return@use GitHubCachedPage(pageNumber, emptyList(), 0, false) to true
          }
          else -> throw httpFailure(response)
        }
      }
      pages += page
      ensureNoDuplicateReleases(pages)
      if (changed) cachedPagesStillUsable = false
      if (!page.hasNext) break
    }
    saveCache(key, pages, latestRate, cached)
    return pages.flatMap(GitHubCachedPage::releases)
  }

  private suspend fun saveCache(
    key: String,
    pages: List<GitHubCachedPage>,
    rate: Pair<Long?, Instant?>?,
    previous: GitHubCachedReleases?,
  ) {
    val first = pages.firstOrNull()
    cache?.save(
      key,
      GitHubCachedReleases(
        cacheKey = key,
        etag = first?.etag,
        lastModified = first?.lastModified,
        rateLimitRemaining = rate?.first ?: previous?.rateLimitRemaining,
        rateLimitResetAt = rate?.second ?: previous?.rateLimitResetAt,
        pages = pages,
      ),
    )
  }

  private suspend fun enrich(parsed: List<GitHubParsedRelease>): List<ReleaseInfo> = parsed.map { item ->
    if (!isValidRelease(item.release, requireDigest = false)) {
      throw UpdateFailure.InvalidConfiguration("Invalid GitHub release metadata")
    }
    val checksumFiles = mutableMapOf<String, List<GitHubChecksumEntry>?>()
    val assets = item.release.assets.map { asset ->
      val digest = asset.digest?.let { value ->
        normalizeSha256(value) ?: throw UpdateFailure.VerificationFailed(VerificationFailureReason.INVALID_DIGEST)
      } ?: discoverDigest(asset, item.assetLocations, checksumFiles)
      ?: throw UpdateFailure.VerificationFailed(VerificationFailureReason.MISSING_DIGEST)
      asset.copy(digest = digest)
    }
    item.release.copy(assets = assets)
  }

  private suspend fun discoverDigest(
    asset: ReleaseAsset,
    locations: List<GitHubAssetLocation>,
    checksumFiles: MutableMap<String, List<GitHubChecksumEntry>?>,
  ): String? {
    for (globalName in GLOBAL_CHECKSUM_NAMES) {
      val location = locations.firstOrNull { it.name.equals(globalName, ignoreCase = true) } ?: continue
      val entries = checksumEntries(location, checksumFiles) ?: continue
      digestFrom(entries, asset.name, allowBare = false)?.let { return it }
    }
    for (suffix in PER_ASSET_CHECKSUM_SUFFIXES) {
      val location = locations.firstOrNull { it.name == asset.name + suffix } ?: continue
      val entries = checksumEntries(location, checksumFiles) ?: continue
      digestFrom(entries, asset.name, allowBare = true)?.let { return it }
    }
    return null
  }

  private fun digestFrom(
    entries: List<GitHubChecksumEntry>,
    assetName: String,
    allowBare: Boolean,
  ): String? {
    val matching = entries.filter { it.fileName == assetName || (allowBare && it.fileName == null) }
    if (matching.isEmpty()) return null
    val digests = matching.map { entry ->
      normalizeSha256(entry.digest) ?: throw UpdateFailure.VerificationFailed(VerificationFailureReason.INVALID_DIGEST)
    }
    if (digests.distinct().size != 1) {
      throw UpdateFailure.VerificationFailed(VerificationFailureReason.INVALID_DIGEST)
    }
    return digests.single()
  }

  private suspend fun checksumEntries(
    location: GitHubAssetLocation,
    checksumFiles: MutableMap<String, List<GitHubChecksumEntry>?>,
  ): List<GitHubChecksumEntry>? {
    val key = location.name + "\n" + location.downloadUrl
    if (!checksumFiles.containsKey(key)) {
      checksumFiles[key] = if (!isAllowedDownloadUrl(location.downloadUrl)) {
        throw UpdateFailure.VerificationFailed(VerificationFailureReason.UNTRUSTED_URL)
      } else {
        val response = execute(HttpRequest(location.downloadUrl, headers = downloadHeaders), apiOnly = false)
        response.use {
          validateResponseUrl(it, apiOnly = false)
          when (it.statusCode) {
            200 -> parseChecksumEntries(readBounded(it))
            404, 304 -> null
            else -> throw httpFailure(it)
          }
        }
      }
    }
    return checksumFiles[key]
  }

  private suspend fun parseMetadata(response: HttpResponse, parse: (String) -> GitHubReleasePage): GitHubReleasePage {
    val encoded = readBounded(response)
    return try {
      parse(encoded)
    } catch (error: Exception) {
      throw UpdateFailure.InvalidConfiguration("Malformed GitHub release metadata: ${error.message}")
    }
  }

  private suspend fun readBounded(response: HttpResponse): String {
    response.header("Content-Length")?.trim()?.toLongOrNull()?.let { length ->
      if (length > security.maxMetadataBytes) metadataTooLarge()
    }
    val body = response.body ?: throw UpdateFailure.InvalidConfiguration("Missing GitHub metadata body")
    val limit = security.maxMetadataBytes
    val chunk = ByteArray(minOf(8192L, limit + 1).toInt())
    var output = ByteArray(minOf(limit + 1, 16L * 1024).toInt())
    var size = 0
    while (true) {
      val read = body.read(chunk)
      if (read == -1) break
      if (read <= 0 || read > chunk.size) throw UpdateFailure.NetworkUnavailable
      if (size.toLong() + read > limit) metadataTooLarge()
      if (size + read > output.size) {
        output = output.copyOf(minOf(limit + 1, maxOf(output.size.toLong() * 2, (size + read).toLong())).toInt())
      }
      chunk.copyInto(output, size, 0, read)
      size += read
    }
    return output.copyOf(size).decodeToString()
  }

  private fun metadataTooLarge(): Nothing =
    throw UpdateFailure.InvalidConfiguration("GitHub metadata exceeds maxMetadataBytes=${security.maxMetadataBytes}")

  private suspend fun execute(request: HttpRequest, apiOnly: Boolean): HttpResponse {
    if (apiOnly) {
      if (!isAllowedApiUrl(request.url)) {
        throw UpdateFailure.VerificationFailed(VerificationFailureReason.UNTRUSTED_URL)
      }
    } else if (!isAllowedDownloadUrl(request.url)) {
      throw UpdateFailure.VerificationFailed(VerificationFailureReason.UNTRUSTED_URL)
    }
    return http.execute(request)
  }

  private fun validateResponseUrl(response: HttpResponse, apiOnly: Boolean) {
    val allowed = if (apiOnly) isAllowedApiUrl(response.requestUrl) else isAllowedDownloadUrl(response.requestUrl)
    if (!allowed) throw UpdateFailure.VerificationFailed(VerificationFailureReason.UNTRUSTED_URL)
  }

  private fun isAllowedApiUrl(url: String): Boolean {
    val parsed = parseUrl(url) ?: return false
    if (!parsed.sameOrigin(api)) return false
    return if (allowLoopbackForTests && isLoopback(parsed.host)) {
      parsed.scheme == "http" || parsed.scheme == "https"
    } else {
      parsed.scheme == "https" && parsed.port == 443
    }
  }

  private fun isAllowedDownloadUrl(url: String): Boolean {
    val parsed = parseUrl(url) ?: return false
    if (parsed.host !in allowedDownloadHosts) return false
    return if (allowLoopbackForTests && isLoopback(parsed.host)) {
      parsed.scheme == "http" || parsed.scheme == "https"
    } else {
      parsed.scheme == "https" && parsed.port == 443
    }
  }

  private fun validateApiBaseUrl(value: String): ApiUrl {
    val parsed = parseUrl(value) ?: throw UpdateFailure.InvalidConfiguration("Invalid GitHub API base URL")
    val allowedHosts = config.allowedApiHosts.map(::normalizeHost).toSet()
    if (parsed.host !in allowedHosts || parsed.hasQuery || parsed.hasFragment || parsed.path.contains('\\')) {
      throw UpdateFailure.InvalidConfiguration("GitHub API host is not allowlisted")
    }
    val local = allowLoopbackForTests && isLoopback(parsed.host)
    if (!local && (parsed.scheme != "https" || parsed.port != 443)) {
      throw UpdateFailure.InvalidConfiguration("GitHub API URL must use HTTPS")
    }
    if (local && parsed.scheme !in setOf("http", "https")) {
      throw UpdateFailure.InvalidConfiguration("Invalid localhost GitHub API URL")
    }
    if (parsed.path.split('/').drop(1).any { it == "." || it == ".." || it.contains('%') }) {
      throw UpdateFailure.InvalidConfiguration("Invalid GitHub API base path")
    }
    return parsed
  }

  private fun hasNextPage(response: HttpResponse): Boolean {
    val link = response.header("Link") ?: return false
    return link.split(',').any { part ->
      val relation = Regex("rel\\s*=\\s*(?:\"([^\"]*)\"|([^;\\s]+))", RegexOption.IGNORE_CASE)
        .find(part)?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }
        ?.split(Regex("\\s+"))
        .orEmpty()
      "<" in part && "next" in relation
    }
  }

  private fun validators(page: GitHubCachedPage?): Map<String, String> = buildMap {
    if (page != null && (page.etag != null || page.lastModified != null)) {
      page.etag?.let { put("If-None-Match", it) }
      page.lastModified?.let { put("If-Modified-Since", it) }
    }
  }

  private fun requireUsable304(page: GitHubCachedPage?): GitHubCachedPage {
    if (page == null || (page.etag == null && page.lastModified == null)) {
      throw UpdateFailure.NetworkUnavailable
    }
    return page
  }

  private fun validHeader(response: HttpResponse, name: String): String? {
    val value = response.header(name)?.trim()?.takeIf(String::isNotEmpty) ?: return null
    if (value.length > MAX_HEADER_LENGTH || value.any { it == '\r' || it == '\n' }) {
      throw UpdateFailure.InvalidConfiguration("Invalid GitHub response header")
    }
    return value
  }

  private fun rateLimit(headers: Map<String, String>): Pair<Long?, Instant?> {
    val remaining = headerValue(headers, "X-RateLimit-Remaining")?.toLongOrNull()?.takeIf { it >= 0 }
    val reset = headerValue(headers, "X-RateLimit-Reset")?.toLongOrNull()?.takeIf { it >= 0 }
      ?.let(Instant::fromEpochSeconds)
    return remaining to reset
  }

  private fun httpFailure(response: HttpResponse): UpdateFailure {
    val retryAfter = retryAfter(response)
    val remaining = response.header("X-RateLimit-Remaining")?.trim()?.toLongOrNull()
    if (response.statusCode == 429 || (response.statusCode == 403 && (remaining == 0L || retryAfter != null)) ||
      (retryAfter != null && response.statusCode == 503)
    ) {
      throw UpdateFailure.RateLimited(retryAfter ?: retryAfterFromRateLimitReset(response))
    }
    if (response.statusCode == 408 || response.statusCode == 504) throw UpdateFailure.Timeout
    throw UpdateFailure.HttpError(response.statusCode)
  }

  private fun retryAfter(response: HttpResponse): Duration? {
    val value = response.header("Retry-After")?.trim()?.takeIf(String::isNotEmpty) ?: return null
    value.toLongOrNull()?.takeIf { it >= 0 }?.let { return it.seconds }
    parseHttpDate(value)?.let { date ->
      val seconds = date.epochSeconds - clock.now().epochSeconds
      return seconds.coerceAtLeast(0).seconds
    }
    return null
  }

  private fun retryAfterFromRateLimitReset(response: HttpResponse): Duration? {
    val reset = response.header("X-RateLimit-Reset")?.trim()?.toLongOrNull()?.takeIf { it >= 0 } ?: return null
    return (reset - clock.now().epochSeconds).coerceAtLeast(0).seconds
  }

  private fun parseHttpDate(value: String): Instant? {
    try {
      return Instant.parse(value)
    } catch (_: Exception) {
    }
    val match = HTTP_DATE.matchEntire(value) ?: return null
    val day = match.groupValues[2].toInt()
    val month = MONTHS.indexOf(match.groupValues[3].replaceFirstChar(Char::titlecase)) + 1
    val year = match.groupValues[4].toInt()
    val hour = match.groupValues[5].toInt()
    val minute = match.groupValues[6].toInt()
    val second = match.groupValues[7].toInt()
    if (month !in 1..12 || hour > 23 || minute > 59 || second > 60 || day < 1 || day > daysInMonth(year, month)) return null
    val days = daysFromCivil(year, month, day)
    return Instant.fromEpochSeconds(days * 86400 + hour * 3600 + minute * 60 + second)
  }

  private suspend fun loadValidCache(key: String, channel: ReleaseChannel): GitHubCachedReleases? {
    val entry = cache?.load(key) ?: return null
    if (!isValidCache(entry, key, channel)) {
      cache.remove(key)
      return null
    }
    return entry
  }

  private fun isValidCache(entry: GitHubCachedReleases, key: String, channel: ReleaseChannel): Boolean {
    if (entry.cacheKey != key || entry.pages.isEmpty() || entry.pages.size > config.maxPages) return false
    if (entry.etag != entry.pages.first().etag || entry.lastModified != entry.pages.first().lastModified) return false
    if (!safeValidator(entry.etag) || !safeValidator(entry.lastModified)) return false
    entry.pages.forEachIndexed { index, page ->
      if (page.page != index + 1 || page.rawCount !in 0..config.perPage || page.releases.size > page.rawCount) return false
      if (!safeValidator(page.etag) || !safeValidator(page.lastModified)) return false
      if (index < entry.pages.lastIndex && !page.hasNext) return false
      if (page.releases.any { !matchesChannel(it, channel) || !isValidRelease(it, requireDigest = true) }) return false
    }
    if (channel == ReleaseChannel.STABLE && (entry.pages.size != 1 || entry.pages.single().hasNext || entry.pages.single().rawCount > 1)) {
      return false
    }
    val releases = entry.releases
    return releases.map(ReleaseInfo::id).distinct().size == releases.size &&
      releases.map { it.version.normalized }.distinct().size == releases.size
  }

  private fun safeValidator(value: String?): Boolean =
    value == null || (value.length <= MAX_HEADER_LENGTH && value.none { it == '\r' || it == '\n' })

  private fun isValidRelease(release: ReleaseInfo, requireDigest: Boolean): Boolean = runCatching {
    val id = release.id.toLongOrNull() ?: return@runCatching false
    if (id <= 0 || id.toString() != release.id || release.version.raw != release.version.normalized) return@runCatching false
    val version = AppVersion.parse(release.version.raw, release.version.code)
    if (version.normalized != release.version.normalized || normalizeTag(release.tagName) != version.normalized) return@runCatching false
    if (release.rolloutPercentage !in 0..100) return@runCatching false
    release.minSupportedVersion?.let { AppVersion.parse(it.raw, it.code) }
    if (release.assets.map(ReleaseAsset::id).distinct().size != release.assets.size ||
      release.assets.map(ReleaseAsset::name).distinct().size != release.assets.size
    ) return@runCatching false
    release.assets.all { asset ->
      val assetId = asset.id.toLongOrNull() ?: return@all false
      val digest = asset.digest
      assetId > 0 && assetId.toString() == asset.id && isSafeAssetName(asset.name) &&
        asset.format == packageFormat(asset.name) && asset.sizeBytes > 0 && isAllowedDownloadUrl(asset.downloadUrl) &&
        (if (requireDigest) digest != null && normalizeSha256(digest) != null else true)
    }
  }.getOrDefault(false)

  private fun matchesChannel(release: ReleaseInfo, channel: ReleaseChannel): Boolean =
    ChannelMatching.matches(
      release = release,
      channel = channel,
      selectors = config.channelSelectors,
      pattern = config.channelPattern,
      filter = config.channelFilter,
    )

  private fun ensureNoDuplicateReleases(pages: List<GitHubCachedPage>) {
    val releases = pages.flatMap(GitHubCachedPage::releases)
    if (releases.map(ReleaseInfo::id).distinct().size != releases.size ||
      releases.map { it.version.normalized }.distinct().size != releases.size
    ) {
      throw UpdateFailure.InvalidConfiguration("Duplicate GitHub release across pages")
    }
  }

  private fun cacheKey(channel: ReleaseChannel): String =
    "${owner.lowercase()}/${repository.lowercase()}/${channel.name.lowercase()}/releases?api=${api.canonical}&per_page=${config.perPage}"

  private data class ApiUrl(
    val scheme: String,
    val host: String,
    val port: Int,
    val basePath: String,
    val canonical: String,
    val hasQuery: Boolean,
    val hasFragment: Boolean,
    val path: String,
  ) {
    fun sameOrigin(other: ApiUrl): Boolean = scheme == other.scheme && host == other.host && port == other.port
  }

  private fun parseUrl(value: String): ApiUrl? {
    if (value.any { it.isISOControl() || it.isWhitespace() }) return null
    val schemeEnd = value.indexOf("://")
    if (schemeEnd <= 0) return null
    val scheme = value.substring(0, schemeEnd).lowercase()
    if (scheme !in setOf("http", "https")) return null
    val remainder = value.substring(schemeEnd + 3)
    val authorityEnd = remainder.indexOfFirst { it == '/' || it == '?' || it == '#' }.takeIf { it >= 0 } ?: remainder.length
    val authority = remainder.substring(0, authorityEnd)
    if (authority.isEmpty() || '@' in authority || '%' in authority || '\\' in authority) return null
    val suffix = remainder.substring(authorityEnd)
    val queryIndex = suffix.indexOf('?')
    val fragmentIndex = suffix.indexOf('#')
    val hasQuery = queryIndex >= 0
    val hasFragment = fragmentIndex >= 0
    if (hasQuery && hasFragment && fragmentIndex < queryIndex) return null
    val path = suffix.substringBefore('?').substringBefore('#')
    val host: String
    val port: Int
    if (authority.startsWith('[')) {
      val close = authority.indexOf(']')
      if (close < 0) return null
      host = authority.substring(1, close).lowercase().removeSuffix(".")
      val after = authority.substring(close + 1)
      if (after.isEmpty()) port = if (scheme == "https") 443 else 80
      else {
        if (!after.startsWith(':') || after.drop(1).toIntOrNull()?.let { it in 1..65535 } != true) return null
        port = after.drop(1).toInt()
      }
    } else {
      if (authority.count { it == ':' } > 1) return null
      val colon = authority.indexOf(':')
      host = (if (colon >= 0) authority.substring(0, colon) else authority).lowercase().removeSuffix(".")
      port = if (colon >= 0) authority.substring(colon + 1).toIntOrNull()?.takeIf { it in 1..65535 } ?: return null else if (scheme == "https") 443 else 80
    }
    if (host.isEmpty() || host.any { !it.isLetterOrDigit() && it != '.' && it != '-' && it != ':' }) return null
    val basePath = path.trimEnd('/')
    if (basePath.split('/').drop(1).any { it.isEmpty() || it == "." || it == ".." }) return null
    val renderedHost = if (':' in host) "[$host]" else host
    val renderedAuthority = if (port == if (scheme == "https") 443 else 80) renderedHost else "$renderedHost:$port"
    return ApiUrl(scheme, host, port, basePath, "$scheme://$renderedAuthority$basePath", hasQuery, hasFragment, path)
  }

  private fun normalizeHost(value: String): String = value.trim().lowercase().removeSuffix(".").removePrefix("[").removeSuffix("]")

  private fun isLoopback(host: String): Boolean = host == "localhost" || host == "127.0.0.1" || host == "::1"

  private fun isSafePathSegment(value: String): Boolean =
    value.isNotEmpty() && value.length <= 100 && value != "." && value != ".." &&
      value.all { it.isLetterOrDigit() || it == '.' || it == '-' || it == '_' }

  private fun headerValue(headers: Map<String, String>, name: String): String? =
    headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

  private fun daysFromCivil(year: Int, month: Int, day: Int): Long {
    val adjustedYear = if (month <= 2) year - 1 else year
    val era = if (adjustedYear >= 0) adjustedYear / 400 else (adjustedYear - 399) / 400
    val yearOfEra = adjustedYear - era * 400
    val adjustedMonth = month + if (month > 2) -3 else 9
    val dayOfYear = (153 * adjustedMonth + 2) / 5 + day - 1
    val dayOfEra = yearOfEra * 365 + yearOfEra / 4 - yearOfEra / 100 + dayOfYear
    return (era * 146097L + dayOfEra - 719468L)
  }

  private fun daysInMonth(year: Int, month: Int): Int = when (month) {
    2 -> if (year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)) 29 else 28
    4, 6, 9, 11 -> 30
    else -> 31
  }

  private companion object {
    val HTTP_DATE = Regex(
      "^(Mon|Tue|Wed|Thu|Fri|Sat|Sun),\\s+(\\d{1,2})\\s+(Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)\\s+(\\d{4})\\s+(\\d{2}):(\\d{2}):(\\d{2})\\s+GMT$",
      RegexOption.IGNORE_CASE,
    )
    val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
  }
}
