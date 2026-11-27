package com.raulshma.kairn.whatsnew

import com.raulshma.kairn.core.AppVersion
import com.raulshma.kairn.core.ReleaseNotes

/**
 * Parses release Markdown into plain-text highlights. HTML is removed rather than rendered, and
 * Markdown links retain only their labels so remote notes cannot introduce actionable URLs.
 */
object WhatsNewMarkdownParser {
  fun parse(release: BundledRelease, locale: String): ParsedReleaseEntry =
    parse(release.version, release.notes, locale, release.title)

  fun parse(
    version: AppVersion,
    notes: ReleaseNotes?,
    locale: String,
    title: String? = null,
  ): ParsedReleaseEntry {
    val markdown = selectLocalizedMarkdown(notes, locale)
    val highlights = mutableListOf<Highlight>()
    val lines = sanitizeDocument(markdown).lines()
    var category = HighlightCategory.OTHER
    var paragraph = mutableListOf<String>()
    var continuationIndex: Int? = null

    fun flushParagraph() {
      val rawText = cleanInline(paragraph.joinToString(" "))
      val label = CATEGORY_LABEL.find(rawText)
      val highlightedCategory = label?.let { categoryForHeading(it.groupValues[1]) } ?: category
      val text = label?.range?.let { rawText.substring(it.last + 1) } ?: rawText
      if (text.isNotEmpty()) highlights += Highlight(highlightedCategory, text)
      paragraph = mutableListOf()
      continuationIndex = null
    }

    fun addHighlight(text: String, highlightedCategory: HighlightCategory) {
      val clean = cleanInline(text)
      if (clean.isEmpty()) return
      highlights += Highlight(highlightedCategory, clean)
    }

    var index = 0
    while (index < lines.size) {
      val raw = lines[index]
      val trimmed = raw.trim()
      val next = lines.getOrNull(index + 1)?.trim().orEmpty()
      val setextHeading = trimmed.isNotEmpty() &&
        !trimmed.startsWith("#") &&
        !BULLET.containsMatchIn(trimmed) &&
        (next.all { it == '=' || it == '-' } && next.length >= 2)

      if (setextHeading) {
        flushParagraph()
        category = categoryForHeading(trimmed)
        index += 2
        continue
      }

      val heading = HEADING.matchEntire(raw)
      if (heading != null) {
        flushParagraph()
        category = categoryForHeading(heading.groupValues[1])
        index++
        continue
      }

      if (trimmed.isEmpty() || HORIZONTAL_RULE.matches(trimmed)) {
        flushParagraph()
        index++
        continue
      }

      val bullet = BULLET.matchEntire(raw)
      if (bullet != null) {
        flushParagraph()
        val content = bullet.groupValues[1]
        val label = CATEGORY_LABEL.find(content)
        val highlightedCategory = label?.let { categoryForHeading(it.groupValues[1]) } ?: category
        val text = label?.range?.let { content.substring(it.last + 1) } ?: content
        val previousSize = highlights.size
        addHighlight(text, highlightedCategory)
        continuationIndex = if (highlights.size > previousSize) highlights.lastIndex else null
        index++
        continue
      }

      val currentContinuationIndex = continuationIndex
      if (currentContinuationIndex != null && raw.firstOrNull()?.isWhitespace() == true) {
        val current = highlights.getOrNull(currentContinuationIndex)
        if (current != null) {
          val continued = cleanInline(trimmed)
          if (continued.isNotEmpty()) {
            highlights[currentContinuationIndex] = current.copy(text = "${current.text} $continued")
          }
          index++
          continue
        }
      }

      paragraph += trimmed
      continuationIndex = null
      index++
    }
    flushParagraph()

    return ParsedReleaseEntry(
      version = version,
      title = title,
      highlights = deduplicate(highlights),
    )
  }

  private fun selectLocalizedMarkdown(notes: ReleaseNotes?, locale: String): String {
    if (notes == null) return ""
    val localized = notes.localized.entries.associate { normalizeLocale(it.key) to it.value }
    val requested = normalizeLocale(locale).ifEmpty { "en" }
    val language = requested.substringBefore('-')
    val candidates = listOf(requested, language, "en")
    candidates.firstOrNull { localized[it]?.isNotBlank() == true }?.let { return localized.getValue(it) }

    localized.entries
      .filter { it.key.substringBefore('-') == "en" && it.value.isNotBlank() }
      .minByOrNull { it.key.length }
      ?.let { return it.value }
    return notes.markdown
  }

  private fun sanitizeDocument(markdown: String): String {
    var text = markdown.replace("\r\n", "\n").replace('\r', '\n')
    val options = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    text = decodeEntities(text)
    text = HTML_COMMENT.replace(text, "")
    for (tag in UNSAFE_TAGS) {
      text = Regex("<$tag\\b[^>]*>.*?</$tag\\s*>", options).replace(text, "")
      text = Regex("<$tag\\b[^>]*>.*", options).replace(text, "")
    }
    text = decodeEntities(text)
    text = LINE_BREAK.replace(text, "\n")
    text = BLOCK_END.replace(text, "\n")
    text = HTML_TAG.replace(text, "")
    text = MARKDOWN_IMAGE.replace(text, "$1")
    text = MARKDOWN_LINK.replace(text, "$1")
    text = MARKDOWN_REFERENCE_LINK.replace(text, "$1")
    return text.filter { it == '\n' || it == '\t' || !it.isISOControl() }
  }

  private fun cleanInline(value: String): String {
    var text = HTML_TAG.replace(value, "")
    text = INLINE_CODE.replace(text, "$1")
    text = STAR_BOLD.replace(text, "$1")
    text = UNDERSCORE_BOLD.replace(text, "$1")
    text = STRIKETHROUGH.replace(text, "$1")
    text = STAR_ITALIC.replace(text, "$1")
    text = UNDERSCORE_ITALIC.replace(text, "$1")
    text = text.replace('`', ' ')
    return text.replace(Regex("\\s+"), " ").trim()
  }

  private fun decodeEntities(value: String): String = NUMERIC_ENTITY.replace(value) { match ->
    val number = match.groupValues[1]
    val codePoint = if (number.startsWith("x", ignoreCase = true)) {
      number.substring(1).toIntOrNull(16)
    } else {
      number.toIntOrNull()
    }
    appendCodePoint(codePoint)
  }.let { decoded ->
    NAMED_ENTITY.replace(decoded) { match -> NAMED_ENTITIES[match.groupValues[1]] ?: match.value }
  }

  private fun appendCodePoint(codePoint: Int?): String {
    if (codePoint == null || codePoint !in 0..0x10FFFF || codePoint in 0xD800..0xDFFF) return "\uFFFD"
    if (codePoint <= Char.MAX_VALUE.code) return codePoint.toChar().toString()
    val adjusted = codePoint - 0x10000
    val high = (adjusted shr 10) + 0xD800
    val low = (adjusted and 0x3FF) + 0xDC00
    return "${high.toChar()}${low.toChar()}"
  }

  private fun normalizeLocale(value: String): String =
    value.trim().replace('_', '-').lowercase()

  private fun categoryForHeading(heading: String): HighlightCategory {
    val normalized = heading.lowercase().filter { it.isLetterOrDigit() || it.isWhitespace() }
      .replace(Regex("\\s+"), " ").trim()
    HEADING_CATEGORIES[normalized]?.let { return it }
    return when {
      "breaking" in normalized || "migration" in normalized -> HighlightCategory.BREAKING
      "security" in normalized || "privacy" in normalized || "vulnerabilit" in normalized ->
        HighlightCategory.SECURITY
      "bug" in normalized || normalized.startsWith("fix") -> HighlightCategory.FIX
      "feature" in normalized || normalized.startsWith("new") -> HighlightCategory.FEATURE
      "improvement" in normalized || "enhancement" in normalized || "performance" in normalized ->
        HighlightCategory.IMPROVEMENT
      else -> HighlightCategory.OTHER
    }
  }

  internal fun deduplicate(highlights: List<Highlight>): List<Highlight> {
    val seen = mutableSetOf<String>()
    return highlights.filter { highlight -> seen.add(deduplicationKey(highlight.text)) }
  }

  internal fun deduplicationKey(text: String): String =
    text.trim().replace(Regex("\\s+"), " ").lowercase()

  private val HEADING = Regex("^\\s{0,3}#{1,6}\\s+(.+?)\\s*#*\\s*$")
  private val BULLET = Regex("^\\s*(?:[-+*]|\\d+[.)])\\s+(?:\\[[ xX]]\\s*)?(.*)$")
  private val HORIZONTAL_RULE = Regex("^\\s*(?:-{3,}|\\*{3,}|_{3,})\\s*$")
  private val CATEGORY_LABEL = Regex(
    "^(feature|improvement|fix|security|breaking(?: change)?)\\s*:\\s*",
    RegexOption.IGNORE_CASE,
  )
  private val HTML_COMMENT = Regex("<!--.*?-->", setOf(RegexOption.DOT_MATCHES_ALL))
  private val UNSAFE_TAGS = listOf("script", "style", "iframe", "object", "embed", "svg", "math", "template")
  private val NUMERIC_ENTITY = Regex("&#(x[0-9a-fA-F]+|[0-9]+);")
  private val NAMED_ENTITY = Regex("&([A-Za-z][A-Za-z0-9]+);")
  private val LINE_BREAK = Regex("<br\\s*/?>|<hr\\s*/?>", RegexOption.IGNORE_CASE)
  private val BLOCK_END = Regex("</(?:p|div|li|ul|ol|h[1-6]|section|article)>", RegexOption.IGNORE_CASE)
  private val HTML_TAG = Regex("<[^>]*>")
  private val MARKDOWN_IMAGE = Regex("!\\[([^]]*)]\\((?:[^()]|\\([^()]*\\))*\\)")
  private val MARKDOWN_LINK = Regex("\\[([^]]+)]\\((?:[^()]|\\([^()]*\\))*\\)")
  private val MARKDOWN_REFERENCE_LINK = Regex("\\[([^]]+)]\\[[^]]*]")
  private val INLINE_CODE = Regex("`+([^`]+)`+")
  private val STAR_BOLD = Regex("\\*\\*([^*]+)\\*\\*")
  private val UNDERSCORE_BOLD = Regex("__([^_]+)__")
  private val STAR_ITALIC = Regex("\\*([^*]+)\\*")
  private val UNDERSCORE_ITALIC = Regex("_([^_]+)_")
  private val STRIKETHROUGH = Regex("~~([^~]+)~~")
  private val NAMED_ENTITIES = mapOf(
    "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ",
    "ndash" to "–", "mdash" to "—", "hellip" to "…", "copy" to "©", "reg" to "®",
  )
  private val HEADING_CATEGORIES = mapOf(
    "feature" to HighlightCategory.FEATURE,
    "features" to HighlightCategory.FEATURE,
    "new" to HighlightCategory.FEATURE,
    "new features" to HighlightCategory.FEATURE,
    "additions" to HighlightCategory.FEATURE,
    "added" to HighlightCategory.FEATURE,
    "what s new" to HighlightCategory.FEATURE,
    "improvement" to HighlightCategory.IMPROVEMENT,
    "improvements" to HighlightCategory.IMPROVEMENT,
    "improved" to HighlightCategory.IMPROVEMENT,
    "enhancement" to HighlightCategory.IMPROVEMENT,
    "enhancements" to HighlightCategory.IMPROVEMENT,
    "changes" to HighlightCategory.IMPROVEMENT,
    "performance" to HighlightCategory.IMPROVEMENT,
    "fix" to HighlightCategory.FIX,
    "fixes" to HighlightCategory.FIX,
    "fixed" to HighlightCategory.FIX,
    "bug fix" to HighlightCategory.FIX,
    "bug fixes" to HighlightCategory.FIX,
    "bugs" to HighlightCategory.FIX,
    "security" to HighlightCategory.SECURITY,
    "privacy" to HighlightCategory.SECURITY,
    "vulnerabilities" to HighlightCategory.SECURITY,
    "breaking" to HighlightCategory.BREAKING,
    "breaking change" to HighlightCategory.BREAKING,
    "breaking changes" to HighlightCategory.BREAKING,
    "migration" to HighlightCategory.BREAKING,
    "other" to HighlightCategory.OTHER,
    "miscellaneous" to HighlightCategory.OTHER,
  )
}
