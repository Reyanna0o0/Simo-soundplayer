package io.github.reyanna.simo.ui

import android.content.Context
import androidx.compose.runtime.staticCompositionLocalOf
import org.json.JSONObject
import java.util.Locale

class Localizer(context: Context, val language: String = "zh-Hans") {
    private val resolved = resolveLanguage(language, context.resources.configuration.locales[0])
    private val strings = JSONObject(context.assets.open("localization/$resolved.json").bufferedReader().use { it.readText() })
    private val additions = runCatching { JSONObject(context.assets.open("localization/android-$resolved.json").bufferedReader().use { it.readText() }) }.getOrElse { JSONObject() }
    fun text(key: String, vararg arguments: Any?): String {
        if (arguments.isEmpty() && !additions.has(key) && !strings.has(key)) {
            runtimeErrors.firstNotNullOfOrNull { template ->
                val pieces = template.split("{#0}")
                if (key.startsWith(pieces[0]) && key.endsWith(pieces[1]) && key.length >= pieces[0].length + pieces[1].length)
                    template to key.substring(pieces[0].length, key.length - pieces[1].length) else null
            }?.let { (template, value) -> return text(template, value) }
        }
        val template = additions.optString(key, strings.optString(key, key))
        // Replace the original template in one pass: filenames/user text may themselves contain placeholders.
        var cursor = 0
        return Regex("\\{#(\\d+)\\}|%%|%(?:(\\d+)\\$)?(?:lld|ld|d|@|s|\\.\\d+f|f)").replace(template) { match ->
            if (match.value == "%%") "%" else {
                val indexed = match.groupValues[1].toIntOrNull()
                val position = indexed ?: match.groupValues[2].toIntOrNull()?.minus(1) ?: cursor++
                arguments.getOrNull(position)?.let { value ->
                    if (indexed == null && match.value.endsWith("f") && value is Number) {
                        val precision = Regex("\\.(\\d+)f").find(match.value)?.groupValues?.get(1)?.toIntOrNull() ?: 6
                        String.format(Locale.getDefault(), "%.$precision" + "f", value.toDouble())
                    } else value.toString()
                } ?: match.value
            }
        }
    }
    companion object {
        private val runtimeErrors = listOf("「{#0}」不是当前可以读取的音频文件。", "当前安装包无法解码「{#0}」，请检查设备架构与音频格式。",
            "无法读取音频：{#0}", "音频格式无效：{#0}", "音频时长无效：{#0}", "音频没有完整采样帧：{#0}", "音频无法解码：{#0}", "WAV 文件不完整：{#0}", "WAV 没有完整采样帧：{#0}")
        val languages = listOf("zh-Hans", "zh-Hant", "en", "ja", "ko")
        fun resolveLanguage(preference: String, locale: Locale): String = preference.takeIf { it in languages } ?: when(locale.language) {
            "zh" -> if (locale.script == "Hant" || locale.country in setOf("TW", "HK", "MO")) "zh-Hant" else "zh-Hans"
            "ja", "ko" -> locale.language
            else -> "en"
        }
    }
}

val LocalStrings = staticCompositionLocalOf<Localizer> { error("Localizer was not provided") }
