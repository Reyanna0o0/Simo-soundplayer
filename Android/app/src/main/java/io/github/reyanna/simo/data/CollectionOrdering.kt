package io.github.reyanna.simo.data

import io.github.reyanna.simo.data.SimoRepository.Companion.cv

suspend fun SimoRepository.reorderFavoriteGroups(expected: List<Long>, ordered: List<Long>) = writeDomain { db ->
    val current = db.rows("SELECT id FROM favorite_group ORDER BY sort_order,id") { it.long("id")!! }
    require(expected.distinct().size == expected.size && ordered.distinct().size == ordered.size && current.toSet() == expected.toSet() && ordered.toSet() == expected.toSet()) { "收藏夹已变化，请重新排序。" }
    ordered.forEachIndexed { index, id -> db.execSQL("UPDATE favorite_group SET sort_order=? WHERE id=?", arrayOf(index, id)) }
}
suspend fun SimoRepository.reorderPlaylistGroups(isClips: Boolean, expected: List<Long>, ordered: List<Long>) = writeDomain { db ->
    val current = db.rows("SELECT id FROM playlist_group WHERE is_clips=? ORDER BY sort_order,id", listOf(if (isClips) 1 else 0)) { it.long("id")!! }
    require(expected.distinct().size == expected.size && ordered.distinct().size == ordered.size && current.toSet() == expected.toSet() && ordered.toSet() == expected.toSet()) { "分类已变化，请重新排序。" }
    ordered.forEachIndexed { index, id -> db.execSQL("UPDATE playlist_group SET sort_order=? WHERE id=? AND is_clips=?", arrayOf(index, id, if (isClips) 1 else 0)) }
}
suspend fun SimoRepository.restoreMediaCategory(workId: Long, ref: MediaRef) = writeDomain { db ->
    val count = when (ref) {
        is MediaRef.Track -> db.update("track", cv("category_override" to null), "id=? AND work_id=?", arrayOf(ref.id.toString(), workId.toString()))
        is MediaRef.Attachment -> db.update("work_attachment", cv("category_key" to "attachments"), "id=? AND work_id=?", arrayOf(ref.id.toString(), workId.toString()))
        else -> error("请选择作品内音轨或附件。")
    }
    require(count == 1) { "条目已不存在。" }
}
