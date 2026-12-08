package com.hinnka.mycamera.raw

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class RawProfileExposureGlTest {
    @Test
    fun autoBlackRenderStaysContinuousAcrossBaselineExposure() {
        val belowThreshold = RawProfileExposureGl.compute(
            profileExposureCompensation = 0f,
            dngBaselineExposure = 1.999f,
            defaultBlackRender = DcpDefaultBlackRender.Auto,
            useRamp = true,
        )
        val atThreshold = RawProfileExposureGl.compute(
            profileExposureCompensation = 0f,
            dngBaselineExposure = 2f,
            defaultBlackRender = DcpDefaultBlackRender.Auto,
            useRamp = true,
        )

        assertTrue(belowThreshold.rampBlack > 0f)
        // Auto 黑位在 ramp 里连续生效，不再在 2 EV 处突然关闭。
        assertEquals(0.005f, atThreshold.rampBlack, 1e-6f)
        val whiteAtThreshold = 2f.pow(-2f)
        assertEquals(
            1f,
            atThreshold.rampSlope * (whiteAtThreshold - atThreshold.rampBlack),
            1e-5f,
        )
        assertEquals(
            DcpDefaultBlackRender.Auto,
            RawProfileExposureGl.resolveDefaultBlackRender(DcpDefaultBlackRender.Auto),
        )
        assertEquals(
            DcpDefaultBlackRender.None,
            RawProfileExposureGl.resolveDefaultBlackRender(
                DcpDefaultBlackRender.Auto,
                outputReferred = true,
            ),
        )
    }

    @Test
    fun largeBaselineExposureRampMapsWhiteToOneWithAutoBlack() {
        val baselineExposureEv = 6.588512f
        val ramp = RawProfileExposureGl.compute(
            profileExposureCompensation = 0f,
            dngBaselineExposure = baselineExposureEv,
            defaultBlackRender = DcpDefaultBlackRender.Auto,
            useRamp = true,
        )

        // BaselineExposure 由 ramp 自己消费：白点必须精确落在 1。
        val white = 2f.pow(-baselineExposureEv)
        assertEquals(0.005f, ramp.rampBlack, 1e-6f)
        assertEquals(1f, ramp.rampSlope * (white - ramp.rampBlack), 1e-5f)
    }

}
