package com.raulshma.kairn.whatsnew

import com.raulshma.kairn.core.AppVersion
import com.raulshma.kairn.core.ReleaseNotes
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

object WhatsNewJsonParser {
  fun parse(
    json: String,
    maxBytes: Int = 2 * 1024 * 1024,
  ): List<BundledRelease> {
    require(maxBytes > 0)
    require(json.encodeToByteArray().size <= maxBytes) { "What's New JSON exceeds $maxBytes bytes" }
    val root = Json.parseToJsonElement(json).jsonObject
    val entries = root["releases"]?.jsonArray ?: throw IllegalArgumentException("Missing releases array")
    val parsed = entries.map { element ->
      val entry = element.jsonObject
      val version = AppVersion.parse(entry.requiredString("version"))
      val notes = entry["notes"]?.let(::parseNotes) ?: ReleaseNotes("")
      BundledRelease(
        version = version,
        title = entry["title"]?.jsonPrimitive?.content,
        notes = notes,
      )
    }
    require(parsed.map { it.version.normalized }.distinct().size == parsed.size) {
      "Duplicate What's New JSON version"
    }
    return parsed
  }

  private fun parseNotes(element: kotlinx.serialization.json.JsonElement): ReleaseNotes = when (element) {
    is JsonObject -> ReleaseNotes(
      markdown = element["markdown"]?.jsonPrimitive?.content.orEmpty(),
      localized = element["localized"]?.jsonObject.orEmpty().mapValues { (_, value) -> value.jsonPrimitive.content },
    )
    else -> ReleaseNotes(element.jsonPrimitive.content)
  }

  private fun JsonObject.requiredString(name: String): String =
    this[name]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
      ?: throw IllegalArgumentException("Missing What's New JSON field: $name")
}
