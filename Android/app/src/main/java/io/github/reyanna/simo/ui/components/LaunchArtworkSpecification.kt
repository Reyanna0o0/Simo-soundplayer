package io.github.reyanna.simo.ui.components

import android.graphics.Path
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min

/** Direct translation of the approved source geometry and monotone timing curve. */
internal data class LaunchArtworkSpecification(
    val sourceWidth: Float,
    val sourceHeight: Float,
    val screenWidth: Float,
    val screenHeight: Float,
    val duration: Double,
    val placement: Placement,
    val tracks: List<Track>,
    val areaReveals: List<Area>,
    val crossing: Crossing,
    val timeMap: List<TimeKey>,
    val revision: Int,
) {
    data class Placement(val scale: Float, val x: Float, val y: Float)
    data class Track(val id: String, val start: Double, val end: Double,
        val width: Float, val clipBelowY: Float?, val path: Path) {
        fun progress(drawing: Double): Float = ((drawing - start) / (end - start)).coerceIn(0.0, 1.0).toFloat()
    }
    data class Area(val x: Float, val y: Float, val width: Float, val height: Float,
        val start: Double, val end: Double) {
        fun progress(drawing: Double): Float = ((drawing - start) / (end - start)).coerceIn(0.0, 1.0).toFloat()
    }
    data class Crossing(val x: Float, val y: Float, val radius: Float,
        val strokeWidth: Float, val activeUntil: Double, val track: String)
    data class TimeKey(val time: Double, val drawing: Double)
    data class ImageFrame(val x: Float, val y: Float, val width: Float, val height: Float)

    private val intervals = timeMap.zipWithNext { left, right -> right.time - left.time }
    private val secants = timeMap.zipWithNext { left, right -> (right.drawing - left.drawing) / (right.time - left.time) }
    private val slopes = timeMap.indices.map { index ->
        when {
            index == 0 -> secants.first()
            index == timeMap.lastIndex -> secants.last()
            secants[index - 1] * secants[index] <= 0 -> 0.0
            else -> {
                val before = 2 * intervals[index] + intervals[index - 1]
                val after = intervals[index] + 2 * intervals[index - 1]
                (before + after) / (before / secants[index - 1] + after / secants[index])
            }
        }
    }

    fun drawing(time: Double): Double {
        if (!time.isFinite() || time <= 0) return 0.0
        if (time >= 1) return 1.0
        val index = (0 until timeMap.lastIndex).firstOrNull {
            time >= timeMap[it].time && time < timeMap[it + 1].time
        } ?: return 1.0
        val left = timeMap[index]
        val right = timeMap[index + 1]
        val span = intervals[index]
        val u = (time - left.time) / span
        val u2 = u * u
        val u3 = u2 * u
        return ((2 * u3 - 3 * u2 + 1) * left.drawing + (u3 - 2 * u2 + u) * span * slopes[index]
            + (-2 * u3 + 3 * u2) * right.drawing + (u3 - u2) * span * slopes[index + 1])
            .coerceIn(left.drawing, right.drawing)
    }

    fun imageFrame(viewWidth: Float, viewHeight: Float): ImageFrame {
        val fit = min(viewWidth / screenWidth, viewHeight / screenHeight)
        return ImageFrame(placement.x * fit,
            (viewHeight - screenHeight * fit) / 2 + placement.y * fit,
            sourceWidth * placement.scale * fit, sourceHeight * placement.scale * fit)
    }

    companion object {
        fun parse(json: String): LaunchArtworkSpecification {
            val root = JSONObject(json)
            val source = root.getJSONArray("sourceSize")
            val screen = root.getJSONArray("screenSize")
            val p = root.getJSONObject("placement")
            val trackArray = root.getJSONArray("tracks")
            val tracks = List(trackArray.length()) { i ->
                val t = trackArray.getJSONObject(i)
                Track(t.getString("id"), t.getDouble("start"), t.getDouble("end"),
                    t.getDouble("width").toFloat(),
                    if (t.has("clipBelowY")) t.getDouble("clipBelowY").toFloat() else null,
                    parsePath(t.getString("d")))
            }
            val areasArray = root.getJSONArray("areaReveals")
            val areas = List(areasArray.length()) { i ->
                val a = areasArray.getJSONObject(i)
                Area(a.getDouble("x").toFloat(), a.getDouble("y").toFloat(), a.getDouble("width").toFloat(),
                    a.getDouble("height").toFloat(), a.getDouble("start"), a.getDouble("end"))
            }
            val c = root.getJSONObject("crossingGuard")
            val center = c.getJSONArray("center")
            val timesArray = root.getJSONArray("timeMap")
            val times = List(timesArray.length()) { i ->
                val t = timesArray.getJSONObject(i)
                TimeKey(t.getDouble("time"), t.getDouble("drawing"))
            }
            require(times.size >= 2 && times.first().time == 0.0 && times.last().time == 1.0)
            require(times.zipWithNext().all { (a, b) -> b.time > a.time && b.drawing >= a.drawing })
            require(tracks.all { it.end > it.start } && areas.all { it.end > it.start })
            require(source.getDouble(0) > 0 && source.getDouble(1) > 0)
            require(screen.getDouble(0) > 0 && screen.getDouble(1) > 0 && root.getDouble("duration") > 0)
            return LaunchArtworkSpecification(source.getDouble(0).toFloat(), source.getDouble(1).toFloat(),
                screen.getDouble(0).toFloat(), screen.getDouble(1).toFloat(), root.getDouble("duration"),
                Placement(p.getDouble("scale").toFloat(), p.getDouble("x").toFloat(), p.getDouble("y").toFloat()),
                tracks, areas, Crossing(center.getDouble(0).toFloat(), center.getDouble(1).toFloat(),
                    c.getDouble("radius").toFloat(), c.getDouble("strokeWidth").toFloat(),
                    c.getDouble("activeUntil"), c.getString("track")), times, root.getInt("revision"))
        }

        /** The source contains explicit absolute M/L/Q/C operations only. */
        private fun parsePath(svg: String): Path {
            val tokens = svg.trim().split(Regex("[\\s,]+"))
            var i = 0
            fun number(): Float = tokens[i++].toFloat()
            return Path().apply {
                while (i < tokens.size) {
                    when (val command = tokens[i++]) {
                        "M" -> moveTo(number(), number())
                        "L" -> lineTo(number(), number())
                        "Q" -> quadTo(number(), number(), number(), number())
                        "C" -> cubicTo(number(), number(), number(), number(), number(), number())
                        else -> error("Unsupported approved-artwork command: $command")
                    }
                }
            }
        }
    }
}

internal object LaunchArtworkTiming {
    const val defaultDrawingDuration = 2.2
    const val exitDuration = 0.38
    const val reducedMotionExitDuration = 0.16
    fun progress(elapsed: Double, duration: Double, reduceMotion: Boolean): Float =
        if (reduceMotion) 1f else (elapsed / duration).coerceIn(0.0, 1.0).toFloat()
    fun opacity(elapsed: Double, duration: Double, reduceMotion: Boolean): Float {
        val exit = if (reduceMotion) reducedMotionExitDuration else exitDuration
        val fraction = max(0.0, min(1.0, (elapsed - duration) / exit))
        return (1 - fraction * fraction * (3 - 2 * fraction)).toFloat()
    }
}
