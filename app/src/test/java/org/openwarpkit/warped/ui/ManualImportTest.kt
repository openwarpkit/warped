package org.openwarpkit.warped.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.openwarpkit.warped.model.ManualSettings
import org.openwarpkit.warped.model.Noise
import org.openwarpkit.warped.model.Protocol
import org.openwarpkit.warped.model.WarpProfile

class ManualImportTest {
    private val initial = ManualSettings(jc = 2, jmin = 4, jmax = 8, i1 = "<t>", i5 = "<c>")
    private val original =
        WarpProfile(
            name = "Work",
            group = "Office",
            protocol = Protocol.WIREGUARD,
            endpoint = "192.0.2.1:2408",
            dns = "192.0.2.2",
            manual = initial,
            noise = Noise.MANUAL,
        )

    @Test
    fun readsOnlyTheEightInterfaceFieldsAndDropsSecrets() {
        val input =
            """
            [Interface]
            PrivateKey = do-not-save==
            Address = 192.0.2.5/32
            DNS = 192.0.2.6
            Jc = 8
            Jmin = 40
            Jmax = 80
            I1 = <b 0xff>
            I2 = <r 8>
            I3 = <rc 10>
            I4 = <rd 12>
            I5 = <t><c>
            S1 = 17
            H1 = 73
            [Peer]
            Endpoint = 192.0.2.7:2408
            PresharedKey = ignore-me==
            I1 = <b 0x1234>
            Jc = 25
            """
                .trimIndent()
        val draft = ProfileDraft(original, false)
        assertTrue(draft.pasteManualFields(input))
        val expected =
            ManualSettings(8, 40, 80, "<b 0xff>", "<r 8>", "<rc 10>", "<rd 12>", "<t><c>")
        assertEquals(original.copy(manual = expected), draft.candidate())
        assertTrue(draft.dirty)
    }

    @Test
    fun partialSnippetKeepsOtherValuesAndBlankSignaturesClearThem() {
        val config = "\uFEFF ; sample\r\n JC=0 # zero\r\ni1 =  ; clear\r\n I3 = <r 4>\r\nI6=ignored"
        assertEquals(initial.copy(jc = 0, i1 = "", i3 = "<r 4>"), initial.importFields(config))
    }

    @Test
    fun appliesRangeAsAPairEvenWhenOneValueWouldInitiallyConflict() {
        assertEquals(
            initial.copy(jmin = 100, jmax = 100),
            initial.importFields("[interface]\nJmin = 100\nJmax = 100"),
        )
    }

    @Test
    fun rejectsAmbiguityAndMalformedValuesAtomically() {
        val draft = ProfileDraft(original, false)
        draft.usePreset("fixture", initial)
        val invalid =
            listOf(
                null,
                "",
                "PrivateKey = hidden\n[Peer]\nJc = 6",
                "[Other]\nJc = 6",
                "Jc = 7\njC = 8",
                "I1 = \ni1 = <t>",
                "[Interface]\nI1 = <t>\n[Interface]\nI2 = <c>",
                "Jc = 4\n[Peer\nI1 = <r 3>",
                "Jmin = 9",
                "Jmax = 2049",
                "Jc = -1",
                "Jc = +1",
                "Jc = 129",
                "Jc = 12345678901234567890",
                "Jc = 7\nJmin = ",
                "Jc = 7\nI2 <r 1>",
                "I5 = <unknown 2>",
                "I3 = <b 0x111>",
                "Jc = 7\nI4 = <r 2049>",
            )
        for (value in invalid) {
            assertFalse(draft.pasteManualFields(value))
            assertEquals(original, draft.candidate())
            assertEquals("fixture", draft.preset)
            assertFalse(draft.dirty)
        }
    }

    @Test
    fun ignoresUnknownKeysWithSimilarPrefixesAndUnknownSectionValues() {
        val config = "I1_label=ignore\nJc_alt=ignore\nJc=6\n[Other]\nI5=not-cps"
        assertEquals(initial.copy(jc = 6), initial.importFields(config))
        assertNull(initial.importFields("I6=ignore\nS1=1\nJc_alt=5"))
    }
}
