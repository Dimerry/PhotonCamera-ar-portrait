package com.hinnka.mycamera.lut

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewColorShaderTest {
    @Test
    fun customLogFilmGrainRunsBeforeLogEncoding() {
        val variant = PreviewColorShaderVariant(
            textureSource = PreviewColorTextureSource.TEXTURE_2D,
            includeExtendedLutCurves = true,
            includeOklchDensity = false,
            includeLchMixer = false,
            includePreLogFilmGrain = true,
            includeVideoLog = true,
        )
        val source = PreviewColorShader.source(variant)

        val grainIndex = source.indexOf("color.rgb = applyDensityFilmGrain(")
        val logIndex = source.indexOf("if (uVideoLogEnabled)")
        val lutIndex = source.indexOf("if (uLutEnabled && uLutIntensity > 0.0)")
        assertTrue(grainIndex >= 0)
        assertTrue(logIndex > grainIndex)
        assertTrue(lutIndex > logIndex)
    }

    @Test
    fun displayPipelineDoesNotInlineFilmGrain() {
        val variant = PreviewColorShaderVariant(
            textureSource = PreviewColorTextureSource.TEXTURE_2D,
            includeExtendedLutCurves = false,
            includeOklchDensity = false,
            includeLchMixer = false,
            includePreLogFilmGrain = false,
        )

        val source = PreviewColorShader.source(variant)
        assertFalse(source.contains("uniform float uFilmGrain;"))
        assertFalse(source.contains("applyDensityFilmGrain("))
    }
}
