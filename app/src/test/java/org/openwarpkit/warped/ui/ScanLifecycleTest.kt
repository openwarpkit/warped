package org.openwarpkit.warped.ui

import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanLifecycleTest {
    @Test
    fun resultIsConsumedOnceByTheOriginalDialog() {
        val navigation = WarpedNavigation()
        assertFalse(navigation.startScan())
        val draft = SubscriptionDraft()
        navigation.importing = draft
        assertTrue(navigation.startScan())
        assertFalse(navigation.startScan())
        assertTrue(navigation.acceptsScan())
        assertSame(draft, navigation.finishScan())
        assertFalse(navigation.acceptsScan())
        assertNull(navigation.finishScan())
        assertTrue(navigation.startScan())
    }

    @Test
    fun closingOrReplacingTheDraftDropsStaleResults() {
        val navigation = WarpedNavigation()
        navigation.importing = SubscriptionDraft()
        assertTrue(navigation.startScan())
        navigation.importing = null
        assertFalse(navigation.acceptsScan())
        navigation.importing = SubscriptionDraft()
        assertNull(navigation.finishScan())
        assertTrue(navigation.startScan())
        assertNull(WarpedNavigation().finishScan())
    }

    @Test
    fun cancelKeepsTypedInputWithoutBindingUnrelatedSources() {
        val draft = SubscriptionDraft()
        draft.input.setTextAndPlaceCursorAtEnd("fixture")
        val navigation = WarpedNavigation()
        navigation.importing = draft
        assertTrue(navigation.startScan())
        navigation.finishScan()
        assertTrue(draft.input.text.toString() == "fixture")
        assertSame(draft, navigation.importing)
        assertTrue(navigation.startScan())
    }
}
