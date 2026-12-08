package com.hinnka.mycamera.raw

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class RawPhotonHdrMetadataTest {
    @Test
    fun `write stores ratio and short gain with their contracts`() {
        val updated = RawPhotonHdrMetadata.write(emptyMap(), 4f, 0.5f)

        assertEquals(4f, RawPhotonHdrMetadata.read(updated)!!, 0f)
        assertEquals(0.5f, RawPhotonHdrMetadata.readFinalShortGain(updated)!!, 0f)
        assertFalse(updated.keys.any { it.contains("Exposure") })
    }

    @Test
    fun `invalid values never replace a valid recipe`() {
        val base = mapOf("unrelated" to "kept")
        // ratio 必须 >= 1：无效输入原样返回
        assertEquals(base, RawPhotonHdrMetadata.write(base, 0.5f, 0.5f))
        // short gain 无效时仍写入 ratio，但不写 gain 合约
        val noGain = RawPhotonHdrMetadata.write(base, 2f, -1f)
        assertEquals(2f, RawPhotonHdrMetadata.read(noGain)!!, 0f)
        assertNull(RawPhotonHdrMetadata.readFinalShortGain(noGain))
    }

    @Test
    fun `standalone DNG summary restores the same complete recipe`() {
        val summary = buildString {
            appendLine("PhotonCamera RAW AE SummaryText v1")
            appendLine("finalShortGain=9.0")
            appendLine("finalHdrRatio=2.0")
            appendLine("hdrNetFinalShortGain=0.5")
            appendLine("hdrNetFinalHdrRatio=4.0")
        }
        val xmp = DngCameraRawProfileXmp.build("Photon HDR", true, false, summary)
            .toString(Charsets.UTF_8)
        val restored = RawPhotonHdrMetadata.restoreFromSummary(
            emptyMap(), DngCameraRawProfileXmp.readSceneExposureSummary(xmp),
        )

        // hdrNetFinal* 优先于 legacy final*
        assertEquals(0.5f, RawPhotonHdrMetadata.readFinalShortGain(restored)!!, 0f)
        assertEquals(4f, RawPhotonHdrMetadata.read(restored)!!, 0f)
    }

    @Test
    fun `unknown short gain contract never falls back to a raw value`() {
        val unknown = mapOf(
            "photonHdrNetSourceToShortGain" to "1.25",
            "photonHdrNetSourceToShortGainContract" to "unknown",
        )
        assertNull(RawPhotonHdrMetadata.readFinalShortGain(unknown))
    }

    @Test
    fun `ambiguous or incomplete embedded recipe cannot replace gallery state`() {
        val existing = mapOf("unrelated" to "preserved")
        val prefix = "PhotonCamera RAW AE SummaryText v1\nfinalShortGain=0.5\nfinalHdrRatio=4.0\n"
        for (suffix in listOf(
            // 重复键：歧义
            "finalShortGain=0.75",
            // 非法 gain
            "hdrNetFinalShortGain=NaN\nhdrNetFinalHdrRatio=4.0",
        )) {
            assertEquals(existing, RawPhotonHdrMetadata.restoreFromSummary(existing, prefix + suffix))
        }
        // 只有 gain、没有 ratio 也不能生效
        assertEquals(
            existing,
            RawPhotonHdrMetadata.restoreFromSummary(
                existing,
                "PhotonCamera RAW AE SummaryText v1\nhdrNetFinalShortGain=0.5",
            ),
        )
    }

    @Test
    fun `foreign summary header is ignored`() {
        val existing = mapOf("unrelated" to "preserved")
        assertEquals(
            existing,
            RawPhotonHdrMetadata.restoreFromSummary(
                existing,
                "Some other tool summary\nfinalShortGain=0.5\nfinalHdrRatio=4.0",
            ),
        )
    }
}
