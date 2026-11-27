package com.raulshma.kairn.whatsnew

import com.raulshma.kairn.core.AppVersion
import com.raulshma.kairn.core.ReleaseInfo
import com.raulshma.kairn.core.ReleaseNotes
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class WhatsNewControllerTest {
  @Test
  fun firstInstallSilentlyStampsCurrentVersion() = runTest {
    val storage = FakeStorage()
    val controller = WhatsNewController(storage)

    val state = controller.refresh(version("2.0.0"), listOf(release("2.0.0")), "en")

    assertEquals(WhatsNewTransition.FIRST_INSTALL, state.transition)
    assertNull(state.pending)
    assertEquals(version("2.0.0"), state.lastSeenVersion)
    assertTrue(state.history.isEmpty())
    assertNull(storage.current.cachedBundle)
  }

  @Test
  fun sameInstallHasNoPendingContent() = runTest {
    val storage = FakeStorage(WhatsNewSnapshot(lastSeenVersion = version("1.0.0")))
    val controller = WhatsNewController(storage)

    val state = controller.refresh(version("1.0.0"), listOf(release("1.0.0")), "en")

    assertEquals(WhatsNewTransition.SAME_INSTALL, state.transition)
    assertNull(state.pending)
    assertEquals(version("1.0.0"), state.lastSeenVersion)
    assertTrue(state.history.isEmpty())
  }

  @Test
  fun upgradeAggregatesExclusiveLowerAndInclusiveUpperRange() = runTest {
    val storage = FakeStorage(WhatsNewSnapshot(lastSeenVersion = version("1.0.0")))
    val controller = WhatsNewController(storage)
    val releases = listOf(
      release("1.2.0", "## Features\n- Current release"),
      release("0.9.0", "## Features\n- Too old"),
      release("1.0.0", "## Features\n- Already seen"),
      release("1.3.0", "## Features\n- Too new"),
      release("1.0.1", "## Fixes\n- Patch release"),
      release("1.1.0", "## Features\n- Minor release"),
    )

    val state = controller.refresh(version("1.2.0"), releases, "en")
    val pending = assertNotNull(state.pending)

    assertEquals(WhatsNewTransition.UPGRADE, pending.transition)
    assertEquals(version("1.0.0"), pending.fromVersion)
    assertEquals(version("1.2.0"), pending.toVersion)
    assertEquals(
      listOf("1.0.1", "1.1.0", "1.2.0"),
      pending.versions.map { it.version.normalized },
    )
    assertEquals(listOf("Minor release", "Current release"), pending.highlights.map { it.text })
    assertEquals(MinimumSignificance.PATCH, pending.versions.first().significance)
    assertEquals(pending.versions, state.history)
    assertEquals(pending.versions, controller.historyFlow.value)
    assertEquals(version("1.0.0"), state.lastSeenVersion)
  }

  @Test
  fun patchOnlyUpgradeRecordsHistoryWithoutPendingByDefault() = runTest {
    val storage = FakeStorage(WhatsNewSnapshot(lastSeenVersion = version("1.0.0")))
    val controller = WhatsNewController(storage)

    val state = controller.refresh(
      version("1.0.1"),
      listOf(release("1.0.1", "## Fixes\n- Crash fix")),
      "en",
    )

    assertEquals(WhatsNewTransition.UPGRADE, state.transition)
    assertNull(state.pending)
    assertEquals(version("1.0.1"), state.lastSeenVersion)
    assertEquals(listOf("1.0.1"), state.history.map { it.version.normalized })
    assertEquals(listOf("Crash fix"), state.history.single().highlights.map { it.text })
    assertNull(storage.current.cachedBundle)
  }

  @Test
  fun minimumSignificanceCanBeLoweredToPatch() = runTest {
    val storage = FakeStorage(WhatsNewSnapshot(lastSeenVersion = version("1.0.0")))
    val controller = WhatsNewController(
      storage,
      WhatsNewConfig(minimumSignificance = MinimumSignificance.PATCH),
    )

    val state = controller.refresh(
      version("1.0.1"),
      listOf(release("1.0.1", "## Fixes\n- Crash fix")),
      "en",
    )

    assertEquals(listOf("Crash fix"), assertNotNull(state.pending).highlights.map { it.text })
    assertEquals(version("1.0.0"), state.lastSeenVersion)
    controller.markSeen()
    assertEquals(version("1.0.1"), controller.lastSeenVersion)
  }

  @Test
  fun curatedBundledAndRemoteHighlightsMergeInPriorityOrderAndDeduplicate() = runTest {
    var callbackCalls = 0
    val config = WhatsNewConfig(
      curated = listOf(
        CuratedRelease(
          version = version("1.1.0"),
          highlights = listOf(
            Highlight(HighlightCategory.FEATURE, "Shared highlight", actionId = "learn-more"),
          ),
        ),
      ),
      bundled = listOf(
        BundledRelease(
          version = version("1.1.0"),
          notes = ReleaseNotes("## Features\n- Bundled highlight\n- Shared highlight"),
        ),
      ),
      actions = mapOf("learn-more" to { callbackCalls++ }),
    )
    val storage = FakeStorage(WhatsNewSnapshot(lastSeenVersion = version("1.0.0")))
    val controller = WhatsNewController(storage, config)

    val pending = assertNotNull(
      controller.refresh(
        version("1.1.0"),
        listOf(
          release(
            "1.1.0",
            "## Features\n- Remote fill-in\n- Shared highlight\n- shared   HIGHLIGHT",
          ),
        ),
        "en",
      ).pending,
    )

    assertEquals(
      listOf("Shared highlight", "Bundled highlight", "Remote fill-in"),
      pending.highlights.map { it.text },
    )
    assertEquals(HighlightSource.CURATED, pending.highlights.first().source)
    assertEquals("learn-more", pending.highlights.first().actionId)
    assertEquals(pending.highlights, pending.versions.single().highlights)
    assertNull(controller.resolveAction(null))
    assertNull(controller.resolveAction("unknown"))
    val action = assertNotNull(controller.resolveAction("learn-more"))
    action.callback()
    assertEquals(1, callbackCalls)
    assertEquals(version("1.0.0"), controller.lastSeenVersion)
  }

  @Test
  fun markdownHeadingsAndBulletsMapToEveryCategoryAndStripHtml() {
    val notes = ReleaseNotes(
      """
      <script>alert("unsafe")</script>
      # Features
      - **Fast** <b>mode</b>
        with [details](javascript:alert(1))
      ## Improvements
      * __Better__ battery
      ## Bug Fixes
      + Fixed crash
      ## Security
      - Safer <img src=x onerror=alert(1)> updates
      ## Breaking Changes
      1. New API
      ## Miscellaneous
      - [Docs](https://example.com) only
      """.trimIndent(),
    )

    val parsed = WhatsNewMarkdownParser.parse(version("2.0.0"), notes, "en")

    assertEquals(HighlightCategory.values().toList(), parsed.highlights.map { it.category })
    assertEquals("Fast mode with details", parsed.highlights.first().text)
    assertEquals("Better battery", parsed.highlights[1].text)
    assertEquals("Safer updates", parsed.highlights[3].text)
    assertEquals("Docs only", parsed.highlights.last().text)
    parsed.highlights.forEach { highlight ->
      assertFalse(highlight.text.contains('<'))
      assertFalse(highlight.text.contains("javascript", ignoreCase = true))
      assertFalse(highlight.text.contains("alert", ignoreCase = true))
      assertNull(highlight.actionId)
    }
  }

  @Test
  fun inlineCategoryLabelsAndSetextHeadingsAreParsed() {
    val notes = ReleaseNotes(
      """
      Fix: Resolved a crash
      Security
      ---------
      - Hardened token storage
      """.trimIndent(),
    )

    val parsed = WhatsNewMarkdownParser.parse(version("1.1.0"), notes, "en")

    assertEquals(HighlightCategory.FIX, parsed.highlights[0].category)
    assertEquals("Resolved a crash", parsed.highlights[0].text)
    assertEquals(HighlightCategory.SECURITY, parsed.highlights[1].category)
    assertEquals("Hardened token storage", parsed.highlights[1].text)
  }

  @Test
  fun localizedNotesPreferCurrentLanguageAndEnglishFallback() = runTest {
    val notes = ReleaseNotes(
      markdown = "## Features\n- English fallback",
      localized = mapOf(
        "fr" to "## Features\n- Notes français",
        "de" to "## Features\n- Deutsche Hinweise",
      ),
    )
    val releases = listOf(release("1.1.0", notes = notes))

    val frenchStorage = FakeStorage(WhatsNewSnapshot(lastSeenVersion = version("1.0.0")))
    val french = WhatsNewController(frenchStorage).refresh(version("1.1.0"), releases, "fr-CA")
    assertEquals(
      listOf("Notes français"),
      assertNotNull(french.pending).highlights.map { it.text },
    )

    val spanishStorage = FakeStorage(WhatsNewSnapshot(lastSeenVersion = version("1.0.0")))
    val spanish = WhatsNewController(spanishStorage).refresh(version("1.1.0"), releases, "es-MX")
    assertEquals(
      listOf("English fallback"),
      assertNotNull(spanish.pending).highlights.map { it.text },
    )
  }

  @Test
  fun downgradeSynchronizesMarkerAndDiscardsPendingCache() = runTest {
    val oldHistory = listOf(
      WhatsNewVersion(version("2.1.0"), MinimumSignificance.MINOR),
    )
    val stalePending = WhatsNewBundle(
      fromVersion = version("3.0.0"),
      toVersion = version("3.1.0"),
      transition = WhatsNewTransition.UPGRADE,
      highlights = listOf(Highlight(HighlightCategory.FEATURE, "Stale")),
    )
    val storage = FakeStorage(
      WhatsNewSnapshot(
        lastSeenVersion = version("3.0.0"),
        history = oldHistory,
        cachedBundle = stalePending,
      ),
    )
    val controller = WhatsNewController(storage)

    val state = controller.refresh(
      version("2.0.0"),
      listOf(release("2.0.0", "## Features\n- Older content")),
      "en",
    )

    assertEquals(WhatsNewTransition.DOWNGRADE, state.transition)
    assertNull(state.pending)
    assertEquals(version("2.0.0"), state.lastSeenVersion)
    assertEquals(oldHistory, state.history)
    assertNull(storage.current.cachedBundle)
  }

  @Test
  fun failedRefreshDoesNotMutateMarkerHistoryOrCache() = runTest {
    val storage = FakeStorage(WhatsNewSnapshot(lastSeenVersion = version("1.0.0")))
    storage.failWrites = true
    val controller = WhatsNewController(storage)

    val state = controller.refresh(
      version("1.1.0"),
      listOf(release("1.1.0", "## Features\n- New content")),
      "en",
    )

    assertNotNull(state.failure)
    assertFalse(state.isRefreshing)
    assertNull(state.pending)
    assertTrue(state.history.isEmpty())
    assertEquals(version("1.0.0"), storage.current.lastSeenVersion)
    assertTrue(storage.current.history.isEmpty())
    assertNull(storage.current.cachedBundle)
  }

  @Test
  fun failedRefreshPreservesPreviouslyPendingContent() = runTest {
    val storage = FakeStorage(WhatsNewSnapshot(lastSeenVersion = version("1.0.0")))
    val controller = WhatsNewController(storage)
    val firstPending = assertNotNull(
      controller.refresh(
        version("1.1.0"),
        listOf(release("1.1.0", "## Features\n- First pending")),
        "en",
      ).pending,
    )
    storage.failWrites = true

    val state = controller.refresh(
      version("1.2.0"),
      listOf(release("1.2.0", "## Features\n- Second pending")),
      "en",
    )

    assertNotNull(state.failure)
    assertSame(firstPending, state.pending)
    assertEquals(version("1.0.0"), state.lastSeenVersion)
    assertEquals(listOf("1.1.0"), state.history.map { it.version.normalized })
    assertSame(firstPending, storage.current.cachedBundle)
  }

  @Test
  fun invalidRemoteVersionDoesNotMarkFirstInstallSeen() = runTest {
    val storage = FakeStorage()
    val controller = WhatsNewController(storage)
    val invalidRelease = release("1.0.0").copy(version = AppVersion("not-a-version"))

    val state = controller.refresh(version("1.0.0"), listOf(invalidRelease), "en")

    assertNotNull(state.failure)
    assertNull(state.lastSeenVersion)
    assertNull(storage.current.lastSeenVersion)
    assertNull(storage.current.cachedBundle)
  }

  @Test
  fun markSeenAndDismissAcknowledgeOnlyExplicitly() = runTest {
    val storage = FakeStorage(WhatsNewSnapshot(lastSeenVersion = version("1.0.0")))
    val controller = WhatsNewController(storage)
    val releases = listOf(
      release("1.1.0", "## Features\n- First"),
      release("1.2.0", "## Features\n- Second"),
    )

    assertNotNull(controller.refresh(version("1.1.0"), releases, "en").pending)
    assertEquals(version("1.0.0"), controller.lastSeenVersion)
    controller.markSeen()
    assertEquals(version("1.1.0"), controller.lastSeenVersion)
    assertNull(controller.pending)
    assertNull(storage.current.cachedBundle)
    assertNull(controller.refresh(version("1.1.0"), releases, "en").pending)

    assertNotNull(controller.refresh(version("1.2.0"), releases, "en").pending)
    controller.dismiss()
    assertEquals(version("1.2.0"), controller.lastSeenVersion)
    assertNull(controller.pending)
    assertNull(storage.current.cachedBundle)
  }

  @Test
  fun acknowledgingAnOlderPresentationDoesNotConsumeNewerPendingContent() = runTest {
    val storage = FakeStorage(WhatsNewSnapshot(lastSeenVersion = version("1.0.0")))
    val controller = WhatsNewController(storage)
    val releases = listOf(
      release("1.1.0", "## Features\n- First"),
      release("1.2.0", "## Features\n- Second"),
    )
    val presented = assertNotNull(controller.refresh(version("1.1.0"), releases, "en").pending)
    val newer = assertNotNull(controller.refresh(version("1.2.0"), releases, "en").pending)

    controller.markSeen(presented)

    assertEquals(version("1.1.0"), controller.lastSeenVersion)
    assertSame(newer, controller.pending)
    assertSame(newer, storage.current.cachedBundle)
  }

  @Test
  fun pendingBundleIsRestoredFromCache() = runTest {
    val storage = FakeStorage(WhatsNewSnapshot(lastSeenVersion = version("1.0.0")))
    val firstController = WhatsNewController(storage)
    val pending = assertNotNull(
      firstController.refresh(
        version("1.1.0"),
        listOf(release("1.1.0", "## Features\n- Cached content")),
        "en",
      ).pending,
    )

    val restoredController = WhatsNewController(storage)
    val initialized = restoredController.initialize()

    assertSame(pending, initialized.pending)
    assertEquals(WhatsNewTransition.UPGRADE, initialized.transition)
    restoredController.dismiss()
    assertNull(storage.current.cachedBundle)
  }

  @Test
  fun prereleasesAreExcludedUnlessConfigured() = runTest {
    val releases = listOf(
      release("1.1.0-beta.1", "## Features\n- Beta content", prerelease = true),
    )
    val storage = FakeStorage(WhatsNewSnapshot(lastSeenVersion = version("1.0.0")))

    val excluded = WhatsNewController(storage).refresh(version("1.1.0"), releases, "en")
    assertNull(excluded.pending)
    assertTrue(excluded.history.isEmpty())

    val includedStorage = FakeStorage(WhatsNewSnapshot(lastSeenVersion = version("1.0.0")))
    val included = WhatsNewController(
      includedStorage,
      WhatsNewConfig(
        includePrereleases = true,
        minimumSignificance = MinimumSignificance.PRERELEASE,
      ),
    ).refresh(version("1.1.0"), releases, "en")
    assertEquals(listOf("Beta content"), assertNotNull(included.pending).highlights.map { it.text })
  }

  @Test
  fun shortCalVerVersionsUseSafeSignificanceOrdering() = runTest {
    val storage = FakeStorage(WhatsNewSnapshot(lastSeenVersion = version("2026.1")))
    val controller = WhatsNewController(storage)

    val state = controller.refresh(
      version("2026.2"),
      listOf(release("2026.2", "## Features\n- Monthly feature")),
      "en",
    )

    assertEquals(MinimumSignificance.MINOR, assertNotNull(state.pending).versions.single().significance)
  }

  @Test
  fun firstInstallCanBeConfiguredToPresentKnownContent() = runTest {
    val storage = FakeStorage()
    val controller = WhatsNewController(storage, WhatsNewConfig(silentFirstInstall = false))

    val state = controller.refresh(
      version("1.1.0"),
      listOf(release("1.1.0", "## Features\n- First-run content")),
      "en",
    )

    assertEquals(WhatsNewTransition.FIRST_INSTALL, assertNotNull(state.pending).transition)
    assertNull(state.lastSeenVersion)
    controller.markSeen()
    assertEquals(version("1.1.0"), controller.lastSeenVersion)
  }

  private fun version(value: String): AppVersion = AppVersion.parse(value)

  private fun release(
    value: String,
    markdown: String = "## Features\n- Notes for $value",
    localized: Map<String, String> = emptyMap(),
    prerelease: Boolean = false,
    notes: ReleaseNotes? = ReleaseNotes(markdown, localized),
  ): ReleaseInfo = ReleaseInfo(
    id = "release-$value",
    version = version(value),
    tagName = "v$value",
    prerelease = prerelease,
    notes = notes,
  )

  private class FakeStorage(initial: WhatsNewSnapshot = WhatsNewSnapshot()) : WhatsNewStorage {
    private val state = MutableStateFlow(initial)
    override val snapshots: Flow<WhatsNewSnapshot> = state
    val current: WhatsNewSnapshot get() = state.value
    var failWrites = false

    override suspend fun read(): WhatsNewSnapshot = state.value

    override suspend fun <T> transaction(
      block: (WhatsNewSnapshot) -> Pair<WhatsNewSnapshot, T>,
    ): T {
      if (failWrites) error("Storage unavailable")
      val (updated, result) = block(state.value)
      state.value = updated
      return result
    }
  }
}
