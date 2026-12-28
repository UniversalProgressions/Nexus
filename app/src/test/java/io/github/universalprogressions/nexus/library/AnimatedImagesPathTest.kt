package io.github.universalprogressions.nexus.library

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AnimatedImagesPathTest {

    @Test
    fun `gif webp and avif use the platform ImageDecoder path`() {
        assertTrue(AnimatedImages.isCandidatePath("a.gif"))
        assertTrue(AnimatedImages.isCandidatePath("a.webp"))
        assertTrue(AnimatedImages.isCandidatePath("a.AVIF"))
        assertFalse(AnimatedImages.isCandidatePath("a.jpg"))
        assertFalse(AnimatedImages.isCandidatePath("a.png"))
        assertFalse(AnimatedImages.isCandidatePath(null))
    }
}
