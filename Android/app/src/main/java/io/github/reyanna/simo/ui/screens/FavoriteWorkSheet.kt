package io.github.reyanna.simo.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.ui.LocalStrings
import io.github.reyanna.simo.ui.components.*
import io.github.reyanna.simo.ui.theme.SimoTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun FavoriteWorkSheet(repository: SimoRepository, library: LibrarySnapshot, workId: Long, onDismiss: () -> Unit, onError: (String) -> Unit) {
    val text = LocalStrings.current
    val scope = rememberCoroutineScope()
    var selected by rememberSaveable(workId) { mutableStateOf((library.favoriteMembership[workId] ?: setOf(1L)).toList()) }
    var creating by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    fun commit(ids: Set<Long>) {
        if (busy) return
        busy = true
        scope.launch {
            try { repository.setFavoriteMembership(workId, ids); onDismiss() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { onError(failure.localizedMessage ?: text.text("保存未完成。")) }
            finally { busy = false }
        }
    }
    SimoSheet({ if (!busy) onDismiss() }, detent = SimoSheetDetent.Half, dismissEnabled = !busy) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
            if (SimoDynamicType.isAccessibility) SimoControlText(text.text("收藏夹"), Modifier.fillMaxWidth().padding(bottom = 8.dp), style = SimoTheme.typography.headline, textAlign = TextAlign.Center)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                SimoPillButton(text.text("取消"), onDismiss, enabled = !busy)
                if (SimoDynamicType.isAccessibility) Spacer(Modifier.weight(1f))
                else SimoControlText(text.text("收藏夹"), Modifier.weight(1f).padding(horizontal = 12.dp), style = SimoTheme.typography.headline, maxLines = 1)
                SimoPillButton(text.text("保存"), { commit(selected.toSet()) }, enabled = !busy && selected.isNotEmpty())
            }
        }
        SimoSeparator()
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SimoControlText(text.text("选择收藏夹"), style = SimoTheme.typography.footnote)
            SimoGroupedCard {
                library.favoriteGroups.forEach { group -> ChoiceRow(group.name, group.id in selected) {
                    if (!busy) selected = if (group.id in selected) selected - group.id else selected + group.id
                } }
                ChoiceRow(text.text("新建收藏夹")) { if (!busy) creating = true }
            }
            if (library.works.firstOrNull { it.id == workId }?.favorite == true) SimoGroupedCard {
                ChoiceRow(text.text("取消收藏这部作品"), destructive = true) { commit(emptySet()) }
            }
        }
    }
    if (creating) CollectionNameDialog(text.text("新建文件夹"), { if (!busy) creating = false }) { name ->
        if (!busy) {
            busy = true
            scope.launch {
                try { val id = repository.saveFavoriteGroup(name); selected = selected + id; creating = false }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) { onError(failure.localizedMessage ?: text.text("保存未完成。")) }
                finally { busy = false }
            }
        }
    }
}
