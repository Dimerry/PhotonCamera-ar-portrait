package com.hinnka.mycamera.raw

import org.junit.Assert.assertEquals
import org.junit.Test

class RawAdaptiveExposureModeTest {
    @Test
    fun resolveKeepsOffWhenAllAlgorithmsAreDisabled() {
        assertEquals(
            RawAdaptiveExposureMode.OFF,
            RawAdaptiveExposureMode.resolve(
                usePhotonHdr = false,
                useQualcommAdrc = false,
            ),
        )
    }

    @Test
    fun resolveKeepsModesMutuallyExclusive() {
        assertEquals(
            RawAdaptiveExposureMode.PHOTON_HDR,
            RawAdaptiveExposureMode.resolve(
                usePhotonHdr = true,
                useQualcommAdrc = false,
            ),
        )
        // Qualcomm ADRC 优先于 Photon HDR
        assertEquals(
            RawAdaptiveExposureMode.QUALCOMM_ADRC,
            RawAdaptiveExposureMode.resolve(
                usePhotonHdr = true,
                useQualcommAdrc = true,
            ),
        )
    }

    @Test
    fun persistedOffDoesNotEnableAnyAlgorithm() {
        assertEquals(
            RawAdaptiveExposureMode.OFF,
            RawAdaptiveExposureMode.fromPersistedValue(value = "OFF"),
        )
        // 旧的 HDRNet 持久化名仍映射到 Photon HDR
        assertEquals(
            RawAdaptiveExposureMode.PHOTON_HDR,
            RawAdaptiveExposureMode.fromPersistedValue(value = "HDRNET"),
        )
    }
}
