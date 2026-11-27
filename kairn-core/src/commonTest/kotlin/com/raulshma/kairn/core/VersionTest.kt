package com.raulshma.kairn.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class VersionTest {
  @Test fun semVerPrecedence() {
    val ordered = listOf("1.0.0-alpha", "1.0.0-alpha.1", "1.0.0-alpha.beta", "1.0.0-beta", "1.0.0-beta.2", "1.0.0-beta.11", "1.0.0-rc.1", "1.0.0")
    ordered.zipWithNext().forEach { (left, right) ->
      assertTrue(AppVersion.parse(left) < AppVersion.parse(right), "$left should precede $right")
    }
    assertEquals(0, AppVersion.parse("v1.2.3+build.9").compareTo(AppVersion.parse("1.2.3+other")))
    assertTrue(AppVersion.parse("1.0.0-999999999999999999999999999999") < AppVersion.parse("1.0.0-1000000000000000000000000000000"))
    assertTrue(AppVersion.parse("999999999999999999999.0.0") > AppVersion.parse("2.0.0"))
  }

  @Test fun malformedVersionsFail() {
    listOf("", "1", "1.2", "01.2.3", "1.02.3", "1.2.03", "1.2.3-01", "1.2.3+", "1.2.3+a..b").forEach {
      assertFailsWith<IllegalArgumentException> { AppVersion.parse(it) }
    }
  }

  @Test fun calVerAndVersionCode() {
    assertTrue(VersionComparators.CalVer.compare(AppVersion.parse("2026.02.01"), AppVersion.parse("2026.1.9")) > 0)
    assertTrue(VersionComparators.VersionCode.compare(AppVersion.parse("9.9.9", 8), AppVersion.parse("1.0.0", 9)) < 0)
    assertFailsWith<IllegalStateException> { VersionComparators.VersionCode.compare(AppVersion.parse("1.0.0"), AppVersion.parse("2.0.0", 2)) }
  }

  @Test fun versionBumpClassifiesChanges() {
    assertEquals(VersionBump.MAJOR, versionBump(AppVersion.parse("1.2.3"), AppVersion.parse("2.0.0")))
    assertEquals(VersionBump.MINOR, versionBump(AppVersion.parse("1.2.3"), AppVersion.parse("1.3.0")))
    assertEquals(VersionBump.PATCH, versionBump(AppVersion.parse("1.2.3"), AppVersion.parse("1.2.4")))
    assertEquals(VersionBump.PRERELEASE, versionBump(AppVersion.parse("1.2.3-beta"), AppVersion.parse("1.2.3")))
  }
}
