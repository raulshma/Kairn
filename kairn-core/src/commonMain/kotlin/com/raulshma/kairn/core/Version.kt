package com.raulshma.kairn.core

import kotlinx.serialization.Serializable

enum class VersionScheme { SEMVER, CALVER, VERSION_CODE }

fun interface VersionComparator {
  fun compare(left: AppVersion, right: AppVersion): Int
}

@Serializable
data class AppVersion(val raw: String, val code: Long? = null) : Comparable<AppVersion> {
  val normalized: String = normalizeTag(raw)

  override fun compareTo(other: AppVersion): Int = VersionComparators.SemVer.compare(this, other)

  companion object {
    fun parse(value: String, versionCode: Long? = null): AppVersion {
      val normalized = normalizeTag(value)
      require(normalized.isNotEmpty()) { "Version must not be blank" }
      require(versionCode == null || versionCode >= 0) { "versionCode must not be negative" }
      VersionComparators.parse(normalized)
      return AppVersion(normalized, versionCode)
    }
  }
}

object VersionComparators {
  val SemVer: VersionComparator = VersionComparator { left, right ->
    val a = parse(left.normalized)
    val b = parse(right.normalized)
    compareCore(a.core, b.core).takeIf { it != 0 } ?: comparePrerelease(a.prerelease, b.prerelease)
  }

  val CalVer: VersionComparator = VersionComparator { left, right ->
    val a = parse(left.normalized, allowSemVer = false)
    val b = parse(right.normalized, allowSemVer = false)
    compareCore(a.core, b.core).takeIf { it != 0 } ?: comparePrerelease(a.prerelease, b.prerelease)
  }

  val VersionCode: VersionComparator = VersionComparator { left, right ->
    val a = left.code ?: error("Missing versionCode for ${left.raw}")
    val b = right.code ?: error("Missing versionCode for ${right.raw}")
    a.compareTo(b)
  }

  fun parse(value: String, allowSemVer: Boolean = true): ParsedVersion {
    val version = normalizeTag(value)
    require(version.count { it == '+' } <= 1) { "Invalid version: $value" }
    val baseAndBuild = version.substringBefore('+')
    val build = version.substringAfter('+', "").takeIf { it.isNotEmpty() }
    if ('+' in version) require(build != null) { "Build metadata must not be empty" }
    build?.split('.')?.forEach { identifier ->
      require(identifier.isNotEmpty() && identifier.all { it.isLetterOrDigit() || it == '-' }) {
        "Invalid build identifier: $identifier"
      }
    }
    val coreAndPre = baseAndBuild.substringBefore('-')
    val prerelease = baseAndBuild.substringAfter('-', "").takeIf { it.isNotEmpty() }
    val core = coreAndPre.split('.')
    val isSemVer = allowSemVer && core.size == 3 && core.all(::isSemVerNumber)
    val isCalVer = !isSemVer && core.size in 2..4 && core.firstOrNull()?.length == 4 && core.all { it.all(Char::isDigit) }
    require(isSemVer || isCalVer) { "Unsupported version: $value" }
    prerelease?.split('.')?.forEach { identifier ->
      require(identifier.isNotEmpty() && identifier.all { it.isLetterOrDigit() || it == '-' }) {
        "Invalid prerelease identifier: $identifier"
      }
      require(identifier.length == 1 || !identifier.all(Char::isDigit) || identifier.first() != '0') {
        "Numeric prerelease identifiers must not have leading zeros"
      }
    }
    return ParsedVersion(core, prerelease?.split('.') ?: emptyList())
  }

  private fun isSemVerNumber(value: String): Boolean =
    value == "0" || (value.firstOrNull()?.isDigit() == true && value.first() != '0' && value.all(Char::isDigit))

  private fun compareCore(left: List<String>, right: List<String>): Int {
    for (index in 0 until maxOf(left.size, right.size)) {
      val comparison = compareNumeric(left.getOrElse(index) { "0" }, right.getOrElse(index) { "0" })
      if (comparison != 0) return comparison
    }
    return 0
  }

  private fun compareNumeric(left: String, right: String): Int {
    val a = left.trimStart('0').ifEmpty { "0" }
    val b = right.trimStart('0').ifEmpty { "0" }
    return a.length.compareTo(b.length).takeIf { it != 0 } ?: a.compareTo(b)
  }

  private fun comparePrerelease(left: List<String>, right: List<String>): Int {
    if (left.isEmpty() && right.isEmpty()) return 0
    if (left.isEmpty()) return 1
    if (right.isEmpty()) return -1
    for (index in 0 until minOf(left.size, right.size)) {
      val a = left[index]
      val b = right[index]
      if (a == b) continue
      val aNumber = a.all(Char::isDigit)
      val bNumber = b.all(Char::isDigit)
      when {
        aNumber && bNumber -> return compareNumeric(a, b)
        aNumber -> return -1
        bNumber -> return 1
        else -> return a.compareTo(b)
      }
    }
    return left.size.compareTo(right.size)
  }

  data class ParsedVersion(val core: List<String>, val prerelease: List<String>)
}

fun normalizeTag(value: String): String = value.trim().removePrefix("v").removePrefix("V")

fun versionBump(from: AppVersion, to: AppVersion): VersionBump {
  val old = VersionComparators.parse(from.normalized).core
  val new = VersionComparators.parse(to.normalized).core
  return when {
    new[0] != old[0] -> VersionBump.MAJOR
    new[1] != old[1] -> VersionBump.MINOR
    new[2] != old[2] -> VersionBump.PATCH
    else -> VersionBump.PRERELEASE
  }
}

enum class VersionBump { MAJOR, MINOR, PATCH, PRERELEASE }
