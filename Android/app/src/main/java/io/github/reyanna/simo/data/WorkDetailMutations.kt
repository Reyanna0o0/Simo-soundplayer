package io.github.reyanna.simo.data

data class WorkMediaOrder(val ref: MediaRef, val categoryKey: String, val sortOrder: Int)
data class WorkDirectLink(val site: String, val sourceUrl: String, val metadataJson: String)
data class OwnedAudioRelinkSnapshot(val work: WorkRecord, val track: TrackRecord)
