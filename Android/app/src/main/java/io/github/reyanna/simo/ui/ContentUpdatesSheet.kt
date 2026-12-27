package io.github.reyanna.simo.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.github.reyanna.simo.catalog.*
import io.github.reyanna.simo.ui.components.*
import io.github.reyanna.simo.ui.screens.ChoiceRow
import io.github.reyanna.simo.ui.theme.SimoTheme

@Composable
internal fun ContentUpdatesSheet(c: CatalogController, rows: List<ContentUpdate>) {
    val text = LocalStrings.current
    val ready = c.checked
    val available = remember(rows, ready) { rows.filter { if (ready) it.applicable else it.flagged }.map { it.workId }.toSet() }
    var chosen by remember(rows, ready) { mutableStateOf(rows.filter { it.applicable }.map { it.workId }.toSet()) }
    var expanded by remember(rows, ready) { mutableStateOf(rows.singleOrNull()?.workId) }
    SimoSheet(c::dismissReview, detent = SimoSheetDetent.Large, dismissEnabled = !c.busy) {
        SimoSheetHeader(text.text("更新作品内容"), c::dismissReview, text.text(if (c.busy) "取消" else "关闭"))
        CatalogProgress(c)
        SimoText(text.text("保留手动分组、顺序和字幕。待核对的文件不会自动替换或移除。"),
            Modifier.padding(horizontal = 16.dp, vertical = 6.dp), style = SimoTheme.typography.footnote)
        if (c.failedChecks > 0) SimoText(text.text("部分作品未更新，请重新核对") + " · " + c.failedChecks, Modifier.padding(16.dp))
        if (!c.busy && available.size > 1) {
            ChoiceRow(text.text(if (chosen == available) "取消全选" else "全选"), chosen == available) {
                chosen = if (chosen == available) emptySet() else available
            }
        }
        LazyColumn(Modifier.weight(1f).testTag("contentRows")) {
            if (rows.isEmpty() && !c.busy && c.failedChecks == 0) item { SimoText(text.text("没有可应用的更新"), Modifier.padding(16.dp)) }
            for (row in rows) {
                item(key = row.workId) {
                    val id = row.workId
                    val details = listOf(
                        text.text("新增文件") to row.added,
                        text.text("附件有变化") to row.revised,
                        text.text("待核对") to row.review
                    ).filter { it.second.isNotEmpty() }
                    val summary = details.joinToString(" · ") { it.first + " " + it.second.size }.ifBlank { text.text("没有可应用的更新") }
                    if (id in available && !c.busy) ChoiceRow(row.title, id in chosen) {
                        chosen = if (id in chosen) chosen - id else chosen + id
                    } else SimoControlText(row.title, Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
                    SimoText(row.source.name + " · " + summary + if (id == expanded) " ▴" else " ▾",
                        Modifier.fillMaxWidth().clickable { expanded = if (id == expanded) null else id }
                            .padding(horizontal = 16.dp, vertical = 10.dp), color = SimoTheme.colors.iconTint)
                    SimoSeparator()
                }
                // Keep the expanded paths next to their work and compose long lists lazily.
                if (row.workId == expanded) {
                    for ((label, files) in listOf("新增文件" to row.added, "附件有变化" to row.revised, "待核对" to row.review)) {
                        if (files.isNotEmpty()) {
                            item { SimoControlText(text.text(label), Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) }
                            items(files) { path -> SimoText(path.removePrefix(row.item.root + "/"),
                                Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = SimoTheme.typography.footnote) }
                        }
                    }
                }
            }
        }
        if (available.isNotEmpty()) SimoPillButton(text.text(if (ready) "应用更新" else "核对所选作品") + " · " + chosen.size, {
            val selected = rows.filter { it.workId in chosen }
            if (ready) c.applyUpdates(selected) else c.checkUpdates(selected)
        }, Modifier.fillMaxWidth().padding(16.dp).testTag("applyContent"), enabled = !c.busy && chosen.isNotEmpty())
    }
}
