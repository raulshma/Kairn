package com.raulshma.kairn.core

class AssetMatcher private constructor(  private val formatPreference: List<PackageFormat>,
  private val requiredTokens: Map<String, (UpdateEnvironment) -> Boolean>,
  private val excludedPatterns: List<Regex>,
  private val allowUniversal: Boolean,
  private val abiPreference: List<String>?,
) {
  fun select(assets: List<ReleaseAsset>, environment: UpdateEnvironment): ReleaseAsset? =
    assets.asSequence()
      .filter { it.format in environment.supportedFormats }
      .filter { asset -> requiredTokens.all { (token, predicate) -> !predicate(environment) || token in asset.labels } }
      .filterNot { asset -> excludedPatterns.any { it.containsMatchIn(asset.name) } }
      .map { asset -> asset to score(asset, environment) }
      .filter { (_, score) -> score > 0 }
      .maxByOrNull { (_, score) -> score }
      ?.first

  private fun score(asset: ReleaseAsset, environment: UpdateEnvironment): Int {
    var score = formatPreference.indexOf(asset.format).let { 100 - it.coerceAtLeast(0) }
    val normalized = asset.name.lowercase()
    val universal = "universal" in asset.labels || normalized.contains("universal")
    if (universal && allowUniversal) score += 20
    val abis = abiPreference ?: environment.supportedAbis
    abis.forEachIndexed { index, abi ->
      if (abi in asset.labels || normalized.contains("-$abi-") || normalized.endsWith("-$abi.${asset.format.name.lowercase()}")) {
        score += 500 - index
      }
    }
    if (environment.formFactor.name.lowercase() in asset.labels) score += 40
    if (asset.sizeBytes <= 0) score = 0
    return score
  }

  class Builder {
    private val formats = mutableListOf(PackageFormat.APK)
    private val required = mutableMapOf<String, (UpdateEnvironment) -> Boolean>()
    private val excluded = mutableListOf<Regex>()
    private var universal = true
    private var preferredAbis: List<String>? = null

    fun preferFormat(format: PackageFormat) = apply { formats.remove(format); formats.add(0, format) }
    fun requireTokenIf(token: String, predicate: (UpdateEnvironment) -> Boolean) = apply { required[token] = predicate }
    fun abiPreference(abis: List<String>) = apply { preferredAbis = abis.toList() }
    fun excludePatterns(vararg patterns: String) = apply { excluded += patterns.map { Regex(GlobMatcher.toRegex(it)) } }
    fun fallbackUniversal(enabled: Boolean = true) = apply { universal = enabled }
    fun build() = AssetMatcher(formats.toList(), required.toMap(), excluded.toList(), universal, preferredAbis)
  }
}

private object GlobMatcher {
  fun toRegex(pattern: String): String = buildString {
    pattern.forEach { character ->
      when (character) {
        '*' -> append(".*")
        '?' -> append('.')
        else -> append(Regex.escape(character.toString()))
      }
    }
  }
}

fun assetMatcher(block: AssetMatcher.Builder.() -> Unit): AssetMatcher = AssetMatcher.Builder().apply(block).build()
