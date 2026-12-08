package com.hinnka.mycamera.raw

import kotlin.math.sqrt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNoException
import org.junit.Test

class DngHdrNetViewfinderGridTest {
    @Test
    fun pgtmRangeCoversHighlightsWithoutMovingExistingKnots() {
        val base = checkNotNull(DngPhotonProfileGainTableGenerator.hdrNetPlan(0f, 2f, 1f))
        val expanded = checkNotNull(DngPhotonProfileGainTableGenerator.hdrNetPlan(
            rendererBaselineExposureEv = 0f,
            hdrRatio = 2f,
            sourceToShortGain = 1f,
            maximumShortIntensity = 1.6f,
        ))
        assertEquals(514, base.pointCount)
        assertEquals(652, expanded.pointCount)
        assertEquals(0.5f, expanded.gamma, 0f)
        for (point in 1 until base.pointCount) {
            val baseRoot = point.toFloat() / base.pointCount
            val expandedRoot = point.toFloat() / expanded.pointCount
            val originalCoordinate = baseRoot * baseRoot / base.mapInputRangeScale
            val expandedCoordinate = expandedRoot * expandedRoot / expanded.mapInputRangeScale
            assertEquals(originalCoordinate, expandedCoordinate, 1e-6f)
        }
        val lastKnot = (expanded.pointCount - 1f) / expanded.pointCount
        assertTrue(sqrt(1.6f * expanded.mapInputRangeScale) <= lastKnot)
        assertEquals(1f, expanded.mapInputWeights.sum() / expanded.mapInputRangeScale, 1e-6f)
    }

    @Test
    fun pgtmTextureLimitStillCoversTheCompleteIntensityRange() {
        val plan = checkNotNull(DngPhotonProfileGainTableGenerator.hdrNetPlan(
            rendererBaselineExposureEv = 3f,
            hdrRatio = 2f,
            sourceToShortGain = 1.7f,
            maximumShortIntensity = 32f,
            maximumTablePoints = 1024,
        ))
        assertEquals(1024, plan.pointCount)
        val sourceCoordinate = 32f / plan.sourceToShortGain
        val tableIndex = sqrt(sourceCoordinate * plan.mapInputWeights.sum() *
            plan.rendererBaselineGain) * plan.pointCount
        assertEquals(1023f, tableIndex, 0.001f)
        assertNull(DngPhotonProfileGainTableGenerator.hdrNetPlan(0f, 2f, 1f,
            maximumShortIntensity = Float.NaN))
        assertNull(DngPhotonProfileGainTableGenerator.hdrNetPlan(0f, 2f, 1f,
            maximumTablePoints = 128))
    }


    @Test
    fun shortGainMetadataIsOnlyTrustedWithItsContract() {
        val legacyProperties = mapOf("photonHdrNetSourceToShortGain" to "1.25")
        // 没有合约的裸值不可信
        assertNull(RawPhotonHdrMetadata.readFinalShortGain(legacyProperties))

        val properties = RawPhotonHdrMetadata.write(
            properties = legacyProperties,
            hdrRatio = 2f,
            finalShortGain = 0.5f,
        )
        assertEquals(2f, checkNotNull(RawPhotonHdrMetadata.read(properties)), 0f)
        assertEquals(0.5f, checkNotNull(RawPhotonHdrMetadata.readFinalShortGain(properties)), 0f)
        // 合约不匹配时不能把旧值当成本次配方
        val unknown = properties + ("photonHdrNetSourceToShortGainContract" to "unknown")
        assertNull(RawPhotonHdrMetadata.readFinalShortGain(unknown))
    }
}
