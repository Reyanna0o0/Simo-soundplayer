package io.github.reyanna.simo.core

import io.github.reyanna.simo.data.CueStatus
import io.github.reyanna.simo.data.SubtitleCue

/** Text-only edits of untimed scripts never synthesize a playback timeline. */
object SubtitleTextEdit {
    fun apply(cues: List<SubtitleCue>, index: Int, text: String, translation: String, start: String, end: String, durationMs: Long?): List<SubtitleCue> {
        require(index in cues.indices)
        val timing = if (start.isBlank() && end.isBlank()) cues.mapIndexed { i, cue ->
            if (i == index) cue.copy(startMs = 0, endMs = 0, status = if (cue.status == CueStatus.UNALIGNED) CueStatus.UNALIGNED else CueStatus.UNTIMED) else cue
        } else {
            val begin = SubtitleTime.parseMilliseconds(start) ?: error("开始时间无效。")
            val finish = if (end.isBlank()) null else SubtitleTime.parseMilliseconds(end) ?: error("结束时间无效。")
            CueEditor.settingEditableRange(cues, index, begin, finish, durationMs) ?: error("字幕时间范围无效。")
        }
        return timing.mapIndexed { i, cue -> if (i == index) cue.copy(text = text, translatedText = translation.takeIf(String::isNotBlank)) else cue }
    }
}
