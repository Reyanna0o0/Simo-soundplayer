package io.github.reyanna.simo.data

/** Immutable scan results; committing the complete source is one SQLite transaction. */
data class SourceScanWork(val work: WorkRecord, val tracks: List<TrackRecord>,
    val attachments: List<AttachmentRecord> = emptyList(), val documentUris: Map<String, String> = emptyMap(),
    val scriptsByFile: Map<String, List<ScriptAssignment>> = emptyMap())

data class RelinkLocation(val relativePath: String, val uri: String, val fileType: String)
