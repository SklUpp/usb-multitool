package usb.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutounattendRawWriteUiTest {
    private val device =
        DeviceIdentity(label = "Kingston DataTraveler", capacityBytes = 15_728_640_000uL)

    private val partitions =
        listOf(
            PartitionTab("1", "VENTOY", readOnly = false, startLba = 0uL, sectorCount = 2048uL),
        )

    private fun ready(): AppUiState =
        AppUiState(
            presence = DevicePresence.Ready,
            device = device,
            partitions = partitions,
            selectedPartitionId = "1",
            vtoyBypassChecks = true,
        )

    private fun parsedDoc(
        sourcePath: String = "/ventoy/autounattend.xml",
        sha: String? = "abc123",
    ) = usb.ventoy.AutounattendDocument(
        existing = null,
        unknownElements = emptyList(),
        boundImages = emptyList(),
        sourcePath = sourcePath,
        templateSha256 = sha,
        sourceText = "<unattend xmlns=\"urn:schemas-microsoft-com:unattend\"/>",
        sourceCharsetName = "UTF-8",
    )

    private fun rawBytes(): ByteArray =
        """
        <unattend xmlns="urn:schemas-microsoft-com:unattend">
          <!-- keep-me -->
        </unattend>
        """.trimIndent().toByteArray()

    @Test
    fun dismissClearsPendingRawWriteWithoutEffect() {
        val asked =
            UiReducer.reduce(
                ready().copy(autounattendState = usb.ventoy.AutounattendState.Parsed(parsedDoc())),
                UiIntent.RequestWriteAutounattendRaw(
                    xmlName = "autounattend.xml",
                    rawBytes = rawBytes(),
                    overwriteXml = true,
                    expectedTemplateSha256 = "abc123",
                    identity = device.identity,
                    attachGeneration = device.attachGeneration,
                ),
            )
        assertTrue(asked.effects.isEmpty())
        assertNotNull(asked.state.rawWritePayload())
        assertEquals(
            DestructiveAction.VENTOY_UNATTEND_XML_WRITE,
            asked.state.confirmation()!!.action,
        )

        val dismissed = UiReducer.reduce(asked.state, UiIntent.DismissDecision)
        assertTrue(dismissed.effects.none { it is UiEffect.WriteAutounattendRaw })
        assertNull(dismissed.state.confirmation())
        assertNull(dismissed.state.rawWritePayload())
    }

    @Test
    fun overwriteConfirmEmitsWriteAutounattendRaw() {
        val bytes = rawBytes()
        val asked =
            UiReducer.reduce(
                ready().copy(autounattendState = usb.ventoy.AutounattendState.Parsed(parsedDoc())),
                UiIntent.RequestWriteAutounattendRaw(
                    xmlName = "autounattend.xml",
                    rawBytes = bytes,
                    overwriteXml = true,
                    allowDestructiveTemplate = false,
                    expectedTemplateSha256 = "abc123",
                    identity = device.identity,
                    attachGeneration = device.attachGeneration,
                ),
            )
        assertTrue(asked.effects.isEmpty())
        assertNull(asked.state.generationPayload())

        val confirmed = UiReducer.reduce(asked.state, UiIntent.ConfirmDecision(asked.state.decisionGeneration))
        val effect = confirmed.effects.single() as UiEffect.WriteAutounattendRaw
        assertEquals("autounattend.xml", effect.xmlName)
        assertTrue(effect.rawBytes.contentEquals(bytes))
        assertTrue(effect.overwriteXml)
        assertEquals("abc123", effect.expectedTemplateSha256)
        assertNull(confirmed.state.rawWritePayload())
        assertNull(confirmed.state.confirmation())
    }

    @Test
    fun staleIdentityYieldsTargetChanged() {
        val refused =
            UiReducer.reduce(
                ready().copy(autounattendState = usb.ventoy.AutounattendState.Parsed(parsedDoc())),
                UiIntent.RequestWriteAutounattendRaw(
                    xmlName = "autounattend.xml",
                    rawBytes = rawBytes(),
                    overwriteXml = true,
                    expectedTemplateSha256 = "abc123",
                    identity = "other-stick",
                    attachGeneration = device.attachGeneration,
                ),
            )
        assertTrue(refused.effects.isEmpty())
        assertNull(refused.state.rawWritePayload())
        assertNull(refused.state.confirmation())
        assertEquals(UiMessage.Key(UiMessageKey.TargetChanged), refused.state.statusMessage)
    }

    @Test
    fun cancelPathIsReducerOnlyNoWriteEffect() {
        // Request then Dismiss never emits WriteAutounattendRaw.
        val asked =
            UiReducer.reduce(
                ready().copy(autounattendState = usb.ventoy.AutounattendState.Parsed(parsedDoc())),
                UiIntent.RequestWriteAutounattendRaw(
                    xmlName = "autounattend.xml",
                    rawBytes = rawBytes(),
                    overwriteXml = true,
                    expectedTemplateSha256 = "abc123",
                    identity = device.identity,
                    attachGeneration = device.attachGeneration,
                ),
            )
        val dismissed = UiReducer.reduce(asked.state, UiIntent.DismissDecision)
        assertTrue(dismissed.effects.none { it is UiEffect.WriteAutounattendRaw })
        assertTrue(asked.effects.none { it is UiEffect.WriteAutounattendRaw })
    }

    @Test
    fun generationOverwriteCarriesOnlyGenerationPayload() {
        val generateAsked =
            UiReducer.reduce(
                ready().copy(autounattendState = usb.ventoy.AutounattendState.Parsed(parsedDoc())),
                UiIntent.RequestGenerateAutounattend(
                    xmlName = "autounattend.xml",
                    params = usb.ventoy.AutounattendParams(languageTag = "en-US"),
                    overwriteXml = true,
                    expectedTemplateSha256 = "abc123",
                ),
            )
        assertNull(generateAsked.state.rawWritePayload())
        assertNotNull(generateAsked.state.generationPayload())

        val confirmed =
            UiReducer.reduce(
                generateAsked.state,
                UiIntent.ConfirmDecision(generateAsked.state.decisionGeneration),
            )
        assertTrue(confirmed.effects.single() is UiEffect.GenerateAutounattend)
        assertTrue(confirmed.effects.none { it is UiEffect.WriteAutounattendRaw })
    }
    }

}
