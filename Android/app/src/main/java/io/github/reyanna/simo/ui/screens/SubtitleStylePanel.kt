package io.github.reyanna.simo.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.reyanna.simo.ui.LocalStrings
import io.github.reyanna.simo.ui.components.*
import io.github.reyanna.simo.ui.theme.SimoTheme
import kotlin.math.roundToInt

@Composable
fun SubtitleStylePanel(settings: Map<String, String>, call: Boolean, set: (String, String) -> Unit) {
    val text = LocalStrings.current
    val prefix = if (call) "subtitle.call" else "subtitle.fullScreen"
    val size = settings["$prefix.fontSize"]?.toFloatOrNull()?.coerceIn(12f, 30f) ?: 17f
    val original = settings["$prefix.showOriginal"] != "false"
    val translation = settings["$prefix.showTranslation"] != "false"
    SimoSectionLabel(text.text("字号"))
    ValueSlider(size, 12f..30f, size.roundToInt().toString()) { set("$prefix.fontSize", it.roundToInt().toString()) }
    SimoSectionLabel(text.text("显示内容"))
    SimoActionRow(text.text("显示原文"), trailing = { SimoSwitch(original, { set("$prefix.showOriginal", it.toString()) }) })
    SimoActionRow(text.text("显示译文"), trailing = { SimoSwitch(translation, { set("$prefix.showTranslation", it.toString()) }) })
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SimoText(text.text("预览"), style = SimoTheme.typography.caption2, color = SimoTheme.colors.secondary)
        if (original) SimoText(text.text("あ、そこはだめ"), style = SimoTheme.typography.body.copy(fontSize = size.sp, lineHeight = (size * 1.4f).sp, fontWeight = FontWeight.Medium))
        if (translation) SimoText(text.text("啊，那里不行"), style = SimoTheme.typography.body.copy(fontSize = (size - 3).sp, lineHeight = ((size - 3) * 1.4f).sp), color = SimoTheme.colors.secondary)
    }
    SimoText(text.text(if (call) "自动保存，适用于所有作品的通话模式。" else "自动保存，适用于所有作品的全屏字幕与普通播放。"), style = SimoTheme.typography.caption, color = SimoTheme.colors.secondary)
    SimoText(text.text("字幕文件放在音频同目录、文件名相同即可自动加载。日文原文 + 中文译文两个文件会自动配对。"), style = SimoTheme.typography.caption, color = SimoTheme.colors.secondary)
}
