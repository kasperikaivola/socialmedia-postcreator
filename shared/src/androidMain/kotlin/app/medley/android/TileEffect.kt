@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.medley.android

import android.content.Context
import android.opengl.GLES20
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import app.medley.engine.NRect
import kotlin.math.min

/** What a collage tile looks like at one instant. Sizes in output pixels. */
internal class TileShape(val crop: NRect, val width: Float, val height: Float, val radius: Float)

/**
 * Fills a fixed-size texture with the part of a video that a tile shows, with rounded corners. The
 * compositor then squeezes that texture into the tile's current size.
 *
 * A tile can be much smaller than its texture, and squeezing without preparation makes fine detail
 * flicker. So each texel here averages 16 samples spread over the area that will end up as one pixel.
 */
internal class TileEffect(private val width: Int, private val height: Int, private val shape: (Long) -> TileShape?) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram = Program(useHdr)

    private inner class Program(useHdr: Boolean) : BaseGlShaderProgram(useHdr, 1) {
        private val gl = try { GlProgram(VERTEX, FRAGMENT) } catch (e: GlUtil.GlException) { throw VideoFrameProcessingException(e) }

        init {
            gl.setBufferAttribute("aPosition", GlUtil.getNormalizedCoordinateBounds(), GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE)
        }

        override fun configure(inputWidth: Int, inputHeight: Int) = Size(width, height)

        override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
            // A closed tile still delivers its frames; the compositor hides them.
            val s = shape(presentationTimeUs) ?: TileShape(NRect.Full, 2f, 2f, 0f)
            try {
                gl.use()
                gl.setSamplerTexIdUniform("uVideo", inputTexId, 0)
                // Texture space has its origin at the bottom.
                gl.setFloatsUniform("uCrop", floatArrayOf(s.crop.left, 1f - s.crop.bottom, s.crop.width, s.crop.height))
                gl.setFloatsUniform("uPixel", floatArrayOf(s.crop.width / s.width.coerceAtLeast(1f), s.crop.height / s.height.coerceAtLeast(1f)))
                gl.setFloatsUniform("uSize", floatArrayOf(s.width, s.height))
                gl.setFloatUniform("uRadius", min(s.radius, min(s.width, s.height) / 2))
                gl.bindAttributesAndUniforms()
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
                GlUtil.checkGlError()
            } catch (e: GlUtil.GlException) { throw VideoFrameProcessingException(e, presentationTimeUs) }
        }

        override fun release() {
            super.release()
            try { gl.delete() } catch (e: GlUtil.GlException) { throw VideoFrameProcessingException(e) }
        }
    }

    private companion object {
        const val VERTEX = """#version 100
            attribute vec4 aPosition;
            varying vec2 vAt;
            void main() { gl_Position = aPosition; vAt = aPosition.xy * 0.5 + 0.5; }"""

        const val FRAGMENT = """#version 100
            precision highp float;
            uniform sampler2D uVideo;
            uniform vec4 uCrop;
            uniform vec2 uPixel;
            uniform vec2 uSize;
            uniform float uRadius;
            varying vec2 vAt;
            void main() {
              vec2 uv = uCrop.xy + vAt * uCrop.zw;
              vec3 sum = vec3(0.0);
              for (int y = 0; y < 4; y++) {
                for (int x = 0; x < 4; x++) {
                  sum += texture2D(uVideo, uv + (vec2(float(x), float(y)) - 1.5) * 0.25 * uPixel).rgb;
                }
              }
              vec2 q = abs((vAt - 0.5) * uSize) - (uSize * 0.5 - uRadius);
              float outside = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - uRadius;
              gl_FragColor = vec4(sum / 16.0, clamp(1.0 - outside, 0.0, 1.0));
            }"""
    }
}
