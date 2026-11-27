package com.raulshma.kairn.whatsnew

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class WhatsNewJsonParserTest {
  @Test fun parsesBundledReleasesAndLocalizedNotes() {
    val releases = WhatsNewJsonParser.parse(
      """
      {
        "releases": [
          {
            "version": "1.1.0",
            "title": "Adaptive UI",
            "notes": {
              "markdown": "## Features\n- English",
              "localized": { "fr": "## Features\n- Français" }
            }
          },
          { "version": "1.0.1", "notes": "## Fixes\n- Crash fix" }
        ]
      }
      """.trimIndent(),
    )

    assertEquals(listOf("1.1.0", "1.0.1"), releases.map { it.version.normalized })
    assertEquals("Adaptive UI", releases.first().title)
    assertEquals("## Features\n- Français", releases.first().notes.localized["fr"])
    assertEquals("## Fixes\n- Crash fix", releases.last().notes.markdown)
    assertNull(releases.last().title)
  }

  @Test fun rejectsOversizedMalformedAndDuplicateDocuments() {
    assertFailsWith<IllegalArgumentException> {
      WhatsNewJsonParser.parse("""{"releases":[]}""", maxBytes = 4)
    }
    assertFailsWith<IllegalArgumentException> { WhatsNewJsonParser.parse("{}") }
    assertFailsWith<IllegalArgumentException> {
      WhatsNewJsonParser.parse(
        """{"releases":[{"version":"1.0.0"},{"version":"v1.0.0"}]}""",
      )
    }
  }
}
