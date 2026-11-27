package com.raulshma.kairn.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

object UpdateKit {
  fun create(block: UpdateKitBuilder.() -> Unit): UpdateController = UpdateKitBuilder().apply(block).build()
}

class UpdateKitBuilder {
  lateinit var currentVersion: AppVersion
  var versionCode: Long? = null
  lateinit var installationId: String
  lateinit var source: ReleaseSource
  lateinit var http: HttpTransport
  lateinit var storage: UpdateStorage
  lateinit var platform: UpdatePlatform
  lateinit var downloader: ArtifactDownloader
  var clock: Clock = Clock { kotlin.time.Clock.System.now() }
  var policy: UpdatePolicy? = null
  var policyConfig: PolicyConfig = PolicyConfig()
  var matcher: AssetMatcher = AssetMatcher.Builder().build()
  var artifactStore: ArtifactStore? = null
  var security: SecurityConfig = SecurityConfig()
  var urlValidator: UrlValidator? = null
  var validatorTag: String = "kairn-default"
  var supportedFormats: Set<PackageFormat> = setOf(PackageFormat.APK)
  var supportedAbis: List<String> = emptyList()
  var formFactor: FormFactor = FormFactor.PHONE
  var locale: String = "en"
  var disabledReason: DisabledReason? = null
  var scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

  fun build(): UpdateController {
    val version = currentVersion.copy(code = versionCode ?: currentVersion.code)
    val environment = UpdateEnvironment(
      currentVersion = version,
      supportedFormats = supportedFormats,
      supportedAbis = supportedAbis,
      formFactor = formFactor,
      locale = locale,
      installationId = installationId,
    )
    return UpdateController(
      UpdateKitConfig(
        environment = environment,
        source = source,
        http = http,
        storage = storage,
        platform = platform,
        downloader = downloader,
        artifactStore = requireNotNull(artifactStore) { "artifactStore is required" },
        clock = clock,
        policy = policy ?: DefaultUpdatePolicy(matcher),
        assetMatcher = matcher,
        policyConfig = policyConfig,
        security = security,
        urlValidator = urlValidator ?: HttpsHostValidator(security.allowedDownloadHosts),
        validatorTag = validatorTag,
        disabledReason = disabledReason,
      ),
      scope,
    )
  }
}

class HttpsHostValidator(private val allowedHosts: Set<String>) : UrlValidator {
  override fun isAllowed(url: String): Boolean {
    if (url.any { it.isWhitespace() || it == '\\' || it == '#' }) return false
    val match = Regex("^https://([^/?#]+)(?:[/?#]|$)").find(url) ?: return false
    val authority = match.groupValues[1]
    if ('@' in authority) return false
    val host = authority.substringBefore(':').lowercase()
    val port = authority.substringAfter(':', "").takeIf { it.isNotEmpty() }
    if (port != null && port != "443") return false
    return host in allowedHosts.map(String::lowercase)
  }
}
