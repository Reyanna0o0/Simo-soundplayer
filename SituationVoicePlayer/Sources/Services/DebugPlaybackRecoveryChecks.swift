#if DEBUG
import AVFoundation
import Foundation

/// Explicit simulator-only diagnostic. Uses newly generated temporary audio,
/// real AVAudioEngine and the same interruption notification path as the app.
@MainActor enum DebugPlaybackRecoveryChecks {
    static func run() async {
        let fm = FileManager.default
        let directory = fm.temporaryDirectory.appendingPathComponent("playback-recovery-" + UUID().uuidString)
        var checks: [String] = []
        var failure: String?
        struct CheckFailure: Error { let name: String }
        func check(_ value: Bool, _ name: String) throws {
            guard value else { throw CheckFailure(name: name) }
            checks.append(name)
        }
        func waitForProgress(_ player: PlayerController, after position: Int) async throws {
            for _ in 0..<30 {
                if player.isPlaying && player.positionMS > position { return }
                try await Task.sleep(for: .milliseconds(100))
            }
        }
        do {
            try fm.createDirectory(at: directory, withIntermediateDirectories: true)
            defer { try? fm.removeItem(at: directory) }
            let url = directory.appendingPathComponent("fixture.wav")
            let format = AVAudioFormat(standardFormatWithSampleRate: 22050, channels: 1)!
            let buffer = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: 22050 * 8)!
            buffer.frameLength = buffer.frameCapacity
            for i in 0..<Int(buffer.frameLength) { buffer.floatChannelData![0][i] = Float(sin(Double(i) * 2 * .pi * 220 / 22050)) * 0.01 }
            do {
                let writer = try AVAudioFile(forWriting: url, settings: format.settings)
                try writer.write(from: buffer)
            }

            let item = PlaybackQueueItem(workID: 0, trackID: 1, workTitle: "Recovery fixture", trackTitle: "First",
                                         filePath: url.path, fileType: "wav", durationMS: 8000, category: .main)
            var second = item; second.id = UUID(); second.trackID = 2; second.trackTitle = "Second"
            let player = PlayerController()
            defer { player.pause(immediately: true) }
            player.play(items: [item, second])
            player.seek(to: 1200)
            try await waitForProgress(player, after: 1200)
            try check(player.isPlaying && player.positionMS > 1200, "fixture advances before interruption (playing=\(player.isPlaying), position=\(player.positionMS), duration=\(player.durationMS), error=\(player.errorMessage ?? "none"))")
            let session = AVAudioSession.sharedInstance()
            func interrupt(_ type: AVAudioSession.InterruptionType, options: UInt = 0) {
                NotificationCenter.default.post(name: AVAudioSession.interruptionNotification, object: session,
                    userInfo: [AVAudioSessionInterruptionTypeKey: type.rawValue, AVAudioSessionInterruptionOptionKey: options])
            }
            for deliversEnd in [true, false] {
                interrupt(.began)
                try check(!player.isPlaying, "interruption pauses playback (ended=\(deliversEnd))")
                let saved = player.positionMS
                try session.setActive(false, options: .notifyOthersOnDeactivation)
                if deliversEnd { interrupt(.ended) }
                try check(!player.isPlaying, "no automatic start without resume permission")
                player.togglePlayPause()
                try await waitForProgress(player, after: saved)
                try check(player.isPlaying && player.positionMS > saved, "one manual Play resumes from saved position (ended=\(deliversEnd))")
                try check(player.positionMS < saved + 1500, "recovery does not jump or restart")
                try check(player.currentItem?.id == item.id && player.queue.items.map(\.id) == [item.id, second.id], "recovery preserves item and queue")
            }
            let beforeLateEnd = player.positionMS
            interrupt(.ended, options: AVAudioSession.InterruptionOptions.shouldResume.rawValue)
            try await Task.sleep(for: .milliseconds(200))
            try check(player.isPlaying && player.positionMS >= beforeLateEnd, "late ended does not restart the recovered session")
            player.pause(immediately: true)

            // Prove recovery really reopens the file, and retries safely when
            // a provider temporarily cannot supply it, instead of silently
            // setting the player's UI to playing with no scheduled audio.
            let engine = AudioPlaybackEngine()
            defer { engine.stop() }
            try session.setCategory(.playback, mode: .spokenAudio)
            try session.setActive(true)
            try engine.load(url: url)
            try engine.play(fromMilliseconds: 1000)
            engine.pause()
            engine.prepareForInterruptionRecovery()
            let hidden = directory.appendingPathComponent("temporarily-unavailable.wav")
            try fm.moveItem(at: url, to: hidden)
            var failedAsExpected = false
            do { try engine.play(fromMilliseconds: 1000) } catch { failedAsExpected = true }
            try check(failedAsExpected, "interruption recovery rebuilds from the original file")
            try fm.moveItem(at: hidden, to: url)
            try engine.play(fromMilliseconds: 1000)
            try await Task.sleep(for: .milliseconds(250))
            try check(engine.isPlaying && engine.currentPositionMS > 1000, "temporary recovery failure can be retried")
            engine.pause()
            try? session.setActive(false, options: .notifyOthersOnDeactivation)
        } catch { failure = String(describing: error) }
        let report: [String: Any] = ["passed": failure == nil, "checks": checks, "failure": failure ?? "",
                                   "scope": "Synthetic interruptions and real local AVAudioEngine; not a real phone call"]
        let destination = fm.urls(for: .documentDirectory, in: .userDomainMask)[0].appendingPathComponent("playback-recovery-checks.json")
        if let data = try? JSONSerialization.data(withJSONObject: report, options: [.prettyPrinted, .sortedKeys]) {
            try? data.write(to: destination, options: .atomic)
        }
    }
}
#endif
