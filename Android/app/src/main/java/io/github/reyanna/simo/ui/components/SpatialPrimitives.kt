package io.github.reyanna.simo.ui.components

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Surface
import kotlin.math.*

/** Derived model output only. An absent depth model must never be replaced with a synthetic field. */
data class SpatialDepthField(val width: Int, val height: Int, val values: ByteArray) {
    init { require(width in 2..2048 && height in 2..2048 && values.size == width * height) }
    companion object {
        fun normalize(width: Int, height: Int, prediction: FloatArray): SpatialDepthField {
            require(width in 2..2048 && height in 2..2048 && prediction.size == width * height)
            require(prediction.all { it.isFinite() }) { "Depth prediction contains non-finite values" }
            val sorted = prediction.sortedArray()
            val low = sorted[prediction.size / 100]; val high = sorted[prediction.size * 99 / 100]
            require(high - low > maxOf(.00001f, abs(high) * .0001f)) { "Depth prediction has no usable range" }
            return SpatialDepthField(width, height, ByteArray(prediction.size) { ((prediction[it] - low) / (high - low)).coerceIn(0f, 1f).times(255f).roundToInt().toByte() })
        }
    }

    /** The iOS renderer smooths only the depth, at sigma = 2% of its shorter image dimension. */
    fun smoothed(): FloatArray {
        val sigma = minOf(width, height) * .02f
        val radius = ceil(sigma * 3).toInt().coerceAtLeast(1)
        val kernel = FloatArray(radius * 2 + 1) { i -> exp(-.5f * (i - radius).toFloat().pow(2) / (sigma * sigma)) }
        val sum = kernel.sum(); for (i in kernel.indices) kernel[i] /= sum
        val horizontal = FloatArray(values.size)
        for (y in 0 until height) for (x in 0 until width) {
            var value = 0f
            for (i in kernel.indices) value += (values[y * width + (x + i - radius).coerceIn(0, width - 1)].toInt() and 255) / 255f * kernel[i]
            horizontal[y * width + x] = value
        }
        return FloatArray(values.size) { index ->
            val x = index % width; val y = index / width; var value = 0f
            for (i in kernel.indices) value += horizontal[(y + i - radius).coerceIn(0, height - 1) * width + x] * kernel[i]
            value
        }
    }
}

data class SpatialPose(val x: Float = 0f, val y: Float = 0f)

/** Source constants: 30 Hz, relative attitude, 14° range, 0.16 low-pass, 0.025 quiet zone. */
class SpatialPoseTracker(context: Context, private val rotation: () -> Int, private val onPose: (SpatialPose) -> Unit) : SensorEventListener {
    private val manager = context.applicationContext.getSystemService(SensorManager::class.java)
    private val sensor = manager?.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
        ?: manager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private var reference: FloatArray? = null
    private var orientation = -1
    private var filtered = SpatialPose()
    private var published = SpatialPose()
    var running = false; private set
    val available get() = sensor != null
    fun start(): Boolean {
        if (running) return true
        val target = sensor ?: return false
        reference = null; filtered = SpatialPose(); published = SpatialPose()
        running = manager?.registerListener(this, target, 33_333) == true
        return running
    }
    fun stop() {
        manager?.unregisterListener(this); running = false; reference = null; filtered = SpatialPose(); published = SpatialPose(); onPose(published)
    }
    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    override fun onSensorChanged(event: SensorEvent) {
        if (!running) return
        val nextOrientation = rotation()
        if (nextOrientation != orientation) { orientation = nextOrientation; reference = null; filtered = SpatialPose() }
        val current = FloatArray(4); SensorManager.getQuaternionFromVector(current, event.values)
        val base = reference ?: current.copyOf().also { reference = it }
        val q = product(floatArrayOf(base[0], -base[1], -base[2], -base[3]), current)
        val normalX = 2f * (q[1] * q[3] + q[0] * q[2])
        val normalY = 2f * (q[2] * q[3] - q[0] * q[1])
        val range = sin(Math.toRadians(14.0)).toFloat()
        var x = normalX / range; var y = -normalY / range
        when (orientation) {
            Surface.ROTATION_90 -> { val old = x; x = -y; y = old }
            Surface.ROTATION_270 -> { val old = x; x = y; y = -old }
            Surface.ROTATION_180 -> { x = -x; y = -y }
        }
        x = if (x.isFinite()) x.coerceIn(-1f, 1f) else 0f; y = if (y.isFinite()) y.coerceIn(-1f, 1f) else 0f
        filtered = SpatialPose(filtered.x + (x - filtered.x) * .16f, filtered.y + (y - filtered.y) * .16f)
        fun settle(v: Float) = sign(v) * maxOf(0f, abs(v) - .025f) / .975f
        val next = SpatialPose(settle(filtered.x), settle(filtered.y))
        if (hypot(next.x - published.x, next.y - published.y) >= .003f) { published = next; onPose(next) }
    }
    private fun product(a: FloatArray, b: FloatArray) = floatArrayOf(
        a[0] * b[0] - a[1] * b[1] - a[2] * b[2] - a[3] * b[3],
        a[0] * b[1] + a[1] * b[0] + a[2] * b[3] - a[3] * b[2],
        a[0] * b[2] - a[1] * b[3] + a[2] * b[0] + a[3] * b[1],
        a[0] * b[3] + a[1] * b[2] - a[2] * b[1] + a[3] * b[0])
}

/** Model-independent GLES stages, not an enabled feature until real depth inference is integrated. */
object SpatialShaderSource {
    const val vertex = """
        attribute vec2 aPosition;
        attribute vec2 aTexCoord;
        varying vec2 vUV;
        void main() { vUV = aTexCoord; gl_Position = vec4(aPosition, 0.0, 1.0); }
    """
    // Texture coordinates are top-first. Positive Y therefore matches the inverse of Core Image Y.
    const val warp = """
        precision highp float;
        varying vec2 vUV;
        uniform sampler2D uImage;
        uniform sampler2D uDepth;
        uniform vec2 uImageSize;
        uniform vec2 uPose;
        uniform float uAmount;
        void main() {
            float amount = clamp(uAmount, 0.0, 1.0);
            vec2 uv = (vUV - 0.5) / (1.0 + 0.06 * amount) + 0.5;
            vec2 movement = floor(clamp(uPose, -1.0, 1.0) * 300.0 + 0.5) / 300.0;
            float depth = texture2D(uDepth, clamp(uv, 0.0, 1.0)).r;
            float distance = min(uImageSize.x, uImageSize.y) * 0.04;
            vec2 sampleUV = uv + movement * distance * amount * (depth - 0.5) / uImageSize;
            gl_FragColor = texture2D(uImage, clamp(sampleUV, 0.0, 1.0));
        }
    """
    // A separable pass for the outward edge only. Sharp image detail is not blurred.
    const val gaussian = """
        precision highp float;
        varying vec2 vUV;
        uniform sampler2D uImage;
        uniform vec2 uStep;
        uniform float uSigma;
        void main() {
            float sigma = max(0.1, uSigma);
            vec4 sum = vec4(0.0); float weights = 0.0;
            for (int i = -32; i <= 32; i++) {
                float d = float(i) * sigma / 10.0;
                float weight = exp(-0.5 * d * d / (sigma * sigma));
                sum += texture2D(uImage, clamp(vUV + uStep * d, 0.0, 1.0)) * weight;
                weights += weight;
            }
            gl_FragColor = sum / weights;
        }
    """
    // Original outward treatment: 32 points inward / 104 outward, at 390×844.
    const val edges = """
        precision highp float;
        varying vec2 vUV;
        uniform sampler2D uSharp;
        uniform sampler2D uExtendedBlur;
        uniform vec2 uViewport;
        uniform vec4 uRect;
        uniform float uDensity;
        float smoother(float x) { float t = clamp(x, 0.0, 1.0); return t*t*t*(t*(t*6.0-15.0)+10.0); }
        void main() {
            vec2 p = vUV * uViewport;
            float displayScale = min(uViewport.x / 390.0, uViewport.y / 844.0);
            float inner = max(0.001, min(32.0 * displayScale, min(uRect.z, uRect.w) * 0.23));
            float outer = 104.0 * displayScale;
            vec2 distLower = p - uRect.xy;
            vec2 distUpper = uRect.xy + uRect.zw - p;
            float detail = 1.0; float opacity = 1.0;
            if (uRect.x > uDensity) { detail *= smoother(distLower.x/inner); opacity *= smoother((distLower.x+outer)/(inner+outer)); }
            if (uRect.y > uDensity) { detail *= smoother(distLower.y/inner); opacity *= smoother((distLower.y+outer)/(inner+outer)); }
            if (uRect.x+uRect.z < uViewport.x-uDensity) { detail *= smoother(distUpper.x/inner); opacity *= smoother((distUpper.x+outer)/(inner+outer)); }
            if (uRect.y+uRect.w < uViewport.y-uDensity) { detail *= smoother(distUpper.y/inner); opacity *= smoother((distUpper.y+outer)/(inner+outer)); }
            vec2 uv = clamp((p-uRect.xy)/uRect.zw, 0.0, 1.0);
            vec4 color = mix(texture2D(uExtendedBlur, uv), texture2D(uSharp, uv), detail);
            gl_FragColor = vec4(color.rgb * opacity, color.a * opacity);
        }
    """
}
