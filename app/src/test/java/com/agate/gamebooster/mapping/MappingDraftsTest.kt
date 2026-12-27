package com.agate.gamebooster.mapping

import org.junit.Assert.*
import org.junit.Test

class MappingDraftsTest {
    @Test fun draftsBelongToGameAndProfileAndSurviveStaleCompletion() {
        val drafts = MappingDrafts()
        val draft = MappingDraft("game.a", "default", listOf(MappingNodeConfig()), 2400, 1080)
        drafts.remember(draft)
        assertNull(drafts.find("game.b", "default"))
        assertNull(drafts.find("game.a", "other"))
        val newer = draft.copy(nodes = emptyList())
        drafts.remember(newer)
        drafts.saved(draft)
        assertSame(newer, drafts.find("game.a", "default"))
        drafts.saved(newer)
        assertNull(drafts.find("game.a", "default"))
    }

    @Test fun landscapeMetricsAreAlreadyRotatedOnAndroidTen() {
        assertEquals(Triple(2340, 1080, 1), UinputTouchInjector.validatedMetrics(2340, 1080, 1))
        assertEquals(Triple(2400, 1080, 3), UinputTouchInjector.validatedMetrics(0, 0, 3))
        assertEquals(Triple(1080, 2340, 0), UinputTouchInjector.validatedMetrics(1080, 2340, 0))
    }
}
