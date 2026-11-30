package io.github.reyanna.simo.backup

import java.util.Locale

internal data class SchemaObject(val type: String, val name: String, val table: String, val definition: List<String>)

/** Compares stored SQL without changing whitespace or case inside string literals. */
internal fun schemaSqlTokens(sql: String): List<String> {
    val tokens = ArrayList<String>(); var index = 0
    while (index < sql.length) {
        val c = sql[index]
        if (c.isWhitespace()) { index++; continue }
        if (sql.startsWith("--", index)) { index = sql.indexOf('\n', index).takeIf { it >= 0 } ?: sql.length; continue }
        if (sql.startsWith("/*", index)) {
            val end = sql.indexOf("*/", index + 2); require(end >= 0); index = end + 2; continue
        }
        if (c in "'\"`[") {
            val endQuote = if (c == '[') ']' else c; val start = index++
            val value = StringBuilder(); var closed = false
            while (index < sql.length) {
                val next = sql[index++]
                if (next == endQuote) {
                    if (endQuote != ']' && index < sql.length && sql[index] == endQuote) { value.append(endQuote); index++ }
                    else { closed = true; break }
                } else value.append(next)
            }
            require(closed)
            tokens += if (c == '\'') sql.substring(start, index) else value.toString().lowercase(Locale.ROOT)
        } else if (c.isLetterOrDigit() || c == '_') {
            val start = index++
            while (index < sql.length && (sql[index].isLetterOrDigit() || sql[index] == '_' || sql[index] == '$')) index++
            tokens += sql.substring(start, index).lowercase(Locale.ROOT)
        } else { if (c != ';' || sql.substring(index + 1).isNotBlank()) tokens += c.toString(); index++ }
    }
    return tokens
}

internal fun requireBackupSchema(expected: Set<SchemaObject>, actual: Set<SchemaObject>) {
    require(expected == actual) { "备份数据库结构与该版本不符，不能替换当前媒体库。" }
}
