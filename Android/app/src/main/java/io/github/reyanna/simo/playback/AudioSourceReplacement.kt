package io.github.reyanna.simo.playback

import io.github.reyanna.simo.data.MediaRef
import io.github.reyanna.simo.data.QueueItem

/** One library track can occur several times; replacing its source never creates a new occurrence. */
internal fun QueueItem.matchesAudioReplacement(replacement: QueueItem): Boolean =
    mediaRef is MediaRef.Track && replacement.mediaRef is MediaRef.Track &&
        mediaRef == replacement.mediaRef && workId == replacement.workId && !isVideo && !replacement.isVideo

internal fun List<QueueItem>.replacingAudioSource(replacement: QueueItem): List<QueueItem> = map { item ->
    if (item.matchesAudioReplacement(replacement)) replacement.copy(occurrenceId = item.occurrenceId) else item
}

internal fun QueueItem.matchesLinkedFileReplacement(replacement: QueueItem): Boolean =
    mediaRef !is MediaRef.Clip && mediaRef == replacement.mediaRef && workId == replacement.workId && isVideo == replacement.isVideo

internal fun List<QueueItem>.replacingLinkedFileSource(replacement: QueueItem): List<QueueItem> = map { item ->
    if (item.matchesLinkedFileReplacement(replacement)) replacement.copy(occurrenceId = item.occurrenceId) else item
}
