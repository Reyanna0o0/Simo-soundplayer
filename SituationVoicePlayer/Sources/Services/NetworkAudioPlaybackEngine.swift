import AVFoundation
import Combine
import Foundation
import ResourceAccessCore

/// Opt-in development measurements for a single launch. No paths, titles,
/// identifiers, credentials or error descriptions are ever logged.
enum NetworkTiming {
    static let enabled = ProcessInfo.processInfo.environment["SIMO_NETWORK_TIMING"] == "1"

    static func mark(_ event: @autoclosure () -> String) {
        guard enabled else { return }
        print("SIMO_TIMING", Int(ProcessInfo.processInfo.systemUptime * 1_000), event())
    }
}

/// AVPlayer transport only. PlayerController remains the sole owner of the
/// audio session, remote commands, queue, sleep timer, progress and statistics.
@MainActor
final class NetworkAudioPlaybackEngine {
    static var configuredForwardBufferSeconds: Double {
        #if DEBUG && targetEnvironment(simulator)
        let args = CommandLine.arguments
        if let index = args.firstIndex(of: "-networkBufferSeconds"), args.indices.contains(index + 1),
           let value = Double(args[index + 1]), value.isFinite, (0...30).contains(value) { return value }
        #endif
        return 0
    }
    struct Resource {
        let adapter: any ResourceAdapter
        let binding: NetworkLibraryService.TrackBinding
        var path: ResourcePath { binding.reference.path }
    }
    struct IdentityEvidence {
        let sourceID: UUID
        let endpoint: URL
        let path: ResourcePath
        let revision: ResourceRevision
    }

    let player = AVPlayer()
    var onReady: ((Int) -> Void)?
    var onFinished: (() -> Void)?
    var onStateChanged: (() -> Void)?
    var onFailure: ((String) -> Void)?
    private(set) var identityEvidence: IdentityEvidence?
    private(set) var isReady = false
    private(set) var hasFailed = false
    private(set) var changedFileToken: UUID?
    private(set) var recoveryChoices: [NASRecoveryChoice] = []
    var onRelocated: (() -> Void)?
    private var wantsPlayback = false
    private var generation = UUID()
    private var scanSource: UUID?

    private func updateScanBudget() {
        guard let source = scanSource, !hasFailed else { return }
        if !isReady || isSeeking || (wantsPlayback && player.timeControlStatus != .playing) {
            NASReadBudget.shared.update(.buffering, source: source, session: generation)
        } else if wantsPlayback {
            NASReadBudget.shared.update(.playing, source: source, session: generation)
        } else {
            NASReadBudget.shared.end(generation)
        }
    }

    private var preparation: Task<Void, Never>?
    private var preparationTimeout: Task<Void, Never>?
    private var seekTimeout: Task<Void, Never>?
    private var seekQueue = NetworkSeekQueue()
    private var bridge: NetworkResourceLoader?
    private var verifiedCopy: VerifiedAudioCopy?
    private var verificationPercent: Int?
    var onVerification: ((Int?) -> Void)?
    private var lastPreparationProgress = ContinuousClock.now
    private var status: NSKeyValueObservation?
    private var playbackStatus: NSKeyValueObservation?
    private var protection: AnyCancellable?
    private var notifications: [NSObjectProtocol] = []

    var rate: Float = 1 {
        didSet { applyIntent() }
    }
    var isSeeking: Bool { seekQueue.isSeeking }
    var requestedPositionMS: Int? { seekQueue.latestTarget }
    var isActuallyPlaying: Bool {
        isReady && !hasFailed && !isSeeking && wantsPlayback && player.timeControlStatus == .playing && player.rate > 0
    }
    var canMonitorProgress: Bool { isReady && !hasFailed && wantsPlayback && !isSeeking }
    var isBuffering: Bool { player.timeControlStatus == .waitingToPlayAtSpecifiedRate }

    func recoverProgress(at positionMS: Int) {
        guard canMonitorProgress else { return }
        if player.timeControlStatus == .paused {
            // Keep already buffered bytes and do not re-open or re-verify the file.
            applyIntent()
        } else {
            seek(to: positionMS, playing: true)
        }
    }

    func reportStall() {
        guard canMonitorProgress else { return }
        fail(ResourceAccessError.timedOut, message: InterfaceLocalization.text(
            "读取音频数据超时。已保留播放位置，请检查网络或共享后重新连接。"))
    }

    var isWaiting: Bool {
        isReady && !hasFailed && wantsPlayback && (isSeeking || player.timeControlStatus != .playing)
    }
    var positionMS: Int {
        let seconds = player.currentTime().seconds
        return seconds.isFinite && seconds >= 0 ? Int(min(seconds * 1_000, Double(Int.max - 1))) : 0
    }
    var durationMS: Int {
        let seconds = player.currentItem?.duration.seconds ?? .nan
        return seconds.isFinite && seconds > 0 && seconds < Double(Int.max) / 1_000 ? Int(seconds * 1_000) : 0
    }

    init() {
        player.automaticallyWaitsToMinimizeStalling = true
        player.audiovisualBackgroundPlaybackPolicy = .continuesIfPossible
        protection = SpeakerProtection.shared.$isMuted.sink { [weak self] value in self?.player.isMuted = value }
        playbackStatus = player.observe(\.timeControlStatus, options: [.new]) { [weak self] _, _ in
            Task { @MainActor in
                guard let self else { return }
                // Some iOS versions deliver the notification without a newValue.
                NetworkTiming.mark("state \(self.player.timeControlStatus.rawValue)")
                self.updateScanBudget()
                self.onStateChanged?()
            }
        }
    }

    private func verificationProgress(_ received: Int64, _ total: Int64, token: UUID) throws {
        guard generation == token, !hasFailed else { throw CancellationError() }
        lastPreparationProgress = .now
        let percent = Int(Double(received) / Double(total) * 100)
        if percent != verificationPercent {
            verificationPercent = percent
            onVerification?(percent)
        }
    }

    private func clearVerification() {
        guard verificationPercent != nil else { return }
        verificationPercent = nil
        onVerification?(nil)
    }

    func cancelVerification() {
        guard verificationPercent != nil else { return }
        fail(ResourceAccessError.cancelled, message: InterfaceLocalization.text(
            "已取消核对，原关联和续播位置已保留。可重新连接后继续核对。"))
    }

    /// Always prepares paused. Resolution is repeated for a reconnect, so changed
    /// credentials/source bindings are not hidden in a retained network session.
    func load(previous: IdentityEvidence? = nil,
              resolve: @escaping @MainActor () async throws -> Resource) {
        stop()
        NetworkTiming.mark("load")
        let token = generation
        lastPreparationProgress = .now
        preparationTimeout = Task { [weak self] in
            // Time out a stalled read, not a large file that is still advancing.
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(2))
                guard !Task.isCancelled, let self, self.generation == token, !self.isReady else { return }
                if self.lastPreparationProgress.duration(to: .now) >= .seconds(30) {
                    NetworkTiming.mark("timeout prepare")
                    self.fail(ResourceAccessError.timedOut, message: InterfaceLocalization.text(
                        "网络音频准备超时。请检查共享连接后重试，原播放位置已保留。"))
                    return
                }
            }
        }
        preparation = Task { [weak self] in
            do {
                var resource = try await resolve()
                try Task.checkCancellation()
                guard self?.generation == token, self?.hasFailed == false else { return }
                self?.lastPreparationProgress = .now
                self?.scanSource = resource.adapter.connection.id
                self?.updateScanBudget()
                let service = NetworkLibraryService.shared
                let metadata: ResourceMetadata
                var verified: VerifiedAudioCopy?
                var relocated = false
                do {
                    metadata = try await resource.adapter.metadata(at: resource.path)
                } catch ResourceAccessError.notFound {
                    try Task.checkCancellation()
                    let old = resource.binding.reference
                    if let previous {
                        guard previous.sourceID == resource.adapter.connection.id,
                              previous.endpoint == resource.adapter.connection.endpoint,
                              previous.path == resource.path, previous.revision == old.expectedRevision
                        else { throw ResourceAccessError.resourceChanged }
                    }
                    let choices = try await service.recoveryChoices(resource.binding, adapter:resource.adapter)
                    try Task.checkCancellation()
                    guard let self, self.generation == token, !self.hasFailed else { return }
                    guard !choices.isEmpty else { throw ResourceAccessError.notFound }
                    self.recoveryChoices = choices
                    guard choices.count==1, let candidate=choices.first,
                          let digest=AudioRevisionCheck.digest(old.verifiedSHA256 ?? old.expectedRevision?.contentHash)
                    else {
                        self.fail(ResourceAccessError.notFound, message:InterfaceLocalization.text(
                            "原音轨已移走。找到可能的新位置，请核对后重新关联。"))
                        return
                    }
                    let actual=try await resource.adapter.metadata(at:candidate.path)
                    guard actual.size==candidate.bytes, !actual.isDirectory,
                          actual.revision.modifiedAt != nil, actual.revision.size==actual.size else {
                        throw ResourceAccessError.notFound
                    }
                    do {
                        verified=try await AudioRevisionCheck.verify(digest,adapter:resource.adapter,path:candidate.path,
                            candidate:actual) { [weak self] done,total in
                            guard let self else { throw CancellationError() }
                            try await self.verificationProgress(done,total,token:token)
                        }
                    } catch ResourceAccessError.resourceChanged {
                        self.fail(ResourceAccessError.notFound,message:InterfaceLocalization.text(
                            "候选文件与原音轨的内容不一致，已保留原关联。"))
                        return
                    }
                    let updated=try await service.relocate(candidate,adapter:resource.adapter,metadata:actual,proof:digest) {
                        self.generation == token && !self.hasFailed
                    }
                    try Task.checkCancellation()
                    guard self.generation==token, !self.hasFailed else { return }
                    self.clearVerification()
                    self.recoveryChoices=[]
                    self.onRelocated?()
                    resource=Resource(adapter:resource.adapter,binding:updated)
                    metadata=actual
                    relocated=true
                    NetworkTiming.mark("relocated")
                }
                try Task.checkCancellation()

                self?.lastPreparationProgress = .now
                let binding = resource.binding
                let ref = binding.reference
                try service.validate(binding)
                let plan = AudioRevisionCheck.plan(expected: ref.expectedRevision, byteCount: ref.byteCount,
                    savedDigest: ref.verifiedSHA256, current: metadata)
                if let previous, !relocated {
                    let sameLocation = previous.sourceID == resource.adapter.connection.id
                        && previous.endpoint == resource.adapter.connection.endpoint && previous.path == resource.path
                    let match = sameLocation ? previous.revision.match(metadata.revision)
                        : previous.revision.contentMatchAcrossLocations(metadata.revision)
                    // Reconnect may still carry the old timestamp. Only this
                    // exact version at this same location may use its proof.
                    let verifyingOld = sameLocation && previous.revision == ref.expectedRevision && plan != .ordinary
                    guard sameLocation ? match != .different || verifyingOld : match == .same else {
                        throw ResourceAccessError.resourceChanged
                    }
                }
                switch plan {
                case .review:
                    guard let self, self.generation == token else { return }
                    if let old = ref.expectedRevision, old.size == metadata.size,
                       old.modifiedAt != metadata.revision.modifiedAt,
                       ref.verifiedSHA256 == nil, old.contentHash == nil {
                        self.fail(ResourceAccessError.resourceChanged, message: InterfaceLocalization.text(
                            "修改时间已改变，缺少原文件的完整校验记录。请核对当前文件，原播放位置已保留。"))
                    } else {
                        self.fail(ResourceAccessError.resourceChanged)
                    }
                    return
                case .refresh:
                    try Task.checkCancellation()
                    guard self?.generation == token, self?.hasFailed == false else { return }
                    try service.saveVerified(binding, revision: metadata.revision, digest: metadata.revision.contentHash)
                    NetworkTiming.mark("verified server")
                case .compare(let digest):
                    NetworkTiming.mark("verify start")
                    verified = try await AudioRevisionCheck.verify(digest, adapter: resource.adapter,
                        path: resource.path, candidate: metadata) { [weak self] done, total in
                        guard let self else { throw CancellationError() }
                        try await self.verificationProgress(done, total, token: token)
                    }
                    try Task.checkCancellation()
                    guard let self, self.generation == token, !self.hasFailed else { return }
                    try service.saveVerified(binding, revision: metadata.revision, digest: digest)
                    self.clearVerification()
                    NetworkTiming.mark(verified == nil ? "verified stream" : "verified copy")
                case .ordinary:
                    break
                }
                guard let self, self.generation == token, !self.hasFailed else { return }
                self.identityEvidence = IdentityEvidence(sourceID: resource.adapter.connection.id,
                    endpoint: resource.adapter.connection.endpoint, path: resource.path, revision: metadata.revision)
                let asset: AVURLAsset
                if let verified {
                    self.verifiedCopy = verified
                    asset = AVURLAsset(url: verified.url)
                } else {
                    let learn = plan == .ordinary && ref.verifiedSHA256 == nil && ref.expectedRevision == metadata.revision
                    let bridge = try NetworkResourceLoader(adapter: resource.adapter, path: resource.path, metadata: metadata,
                        collector: learn ? AudioDigestCollector(revision: metadata.revision) : nil,
                        onDigest: { [weak self] hash in
                            Task { @MainActor in
                                guard let self, self.generation == token, !self.hasFailed else { return }
                                do {
                                    try NetworkLibraryService.shared.saveVerified(binding, revision: metadata.revision, digest: hash)
                                    NetworkTiming.mark("baseline saved")
                                } catch { /* Learning is optional. Never interrupt playback on a stale write. */ }
                            }
                        }, onBytes: { [weak self] _ in
                            Task { @MainActor in
                                guard let self, self.generation == token, !self.hasFailed, !self.isReady else { return }
                                self.lastPreparationProgress = .now
                            }
                        }, onFailure: { [weak self] error in
                            Task { @MainActor in
                                guard let self, self.generation == token else { return }
                                if case ResourceAccessError.timedOut = error {
                                    NetworkTiming.mark("timeout read")
                                    self.fail(error, message: InterfaceLocalization.text(
                                        "读取音频数据超时。已保留播放位置，请检查网络或共享后重新连接。"))
                                } else if !(error is CancellationError) { self.fail(error) }
                            }
                        })
                    self.bridge = bridge
                    asset = AVURLAsset(url: bridge.url)
                    asset.resourceLoader.setDelegate(bridge, queue: bridge.queue)
                }
                let item = AVPlayerItem(asset: asset)
                item.preferredForwardBufferDuration = Self.configuredForwardBufferSeconds
                self.status = item.observe(\.status, options: [.initial, .new]) { [weak self] _, _ in
                    Task { @MainActor in self?.itemStatusChanged(item, token: token) }
                }
                self.notifications.append(NotificationCenter.default.addObserver(
                    forName: .AVPlayerItemDidPlayToEndTime, object: item, queue: .main) { [weak self] _ in
                    Task { @MainActor in
                        guard let self, self.generation == token, self.wantsPlayback, !self.hasFailed else { return }
                        NASReadBudget.shared.end(token)
                        self.onFinished?()
                    }
                })
                self.notifications.append(NotificationCenter.default.addObserver(
                    forName: .AVPlayerItemFailedToPlayToEndTime, object: item, queue: .main) { [weak self] _ in
                    Task { @MainActor in
                        guard let self, self.generation == token else { return }
                        self.fail(ResourceAccessError.temporarilyUnavailable)
                    }
                })
                if NetworkTiming.enabled {
                    self.notifications.append(NotificationCenter.default.addObserver(
                        forName: .AVPlayerItemPlaybackStalled, object: item, queue: .main) { _ in
                        NetworkTiming.mark("stalled")
                    })
                }
                self.player.replaceCurrentItem(with: item)
            } catch is CancellationError {} catch {
                guard let self, self.generation == token else { return }
                self.fail(error)
            }
        }
    }

    private func itemStatusChanged(_ item: AVPlayerItem, token: UUID) {
        guard generation == token, player.currentItem === item, !hasFailed else { return }
        if item.status == .failed { fail(item.error ?? ResourceAccessError.temporarilyUnavailable) }
        else if item.status == .readyToPlay, !isReady {
            isReady = true
            preparationTimeout?.cancel(); preparationTimeout = nil
            NetworkTiming.mark("ready")
            onReady?(durationMS)
            updateScanBudget()
            onStateChanged?()
        }
    }

    func prepareForSeek() {
        guard scanSource != nil, !hasFailed else { return }
        NASReadBudget.shared.prepareForSeek(generation)
        NetworkTiming.mark("drag")
    }

    func seek(to milliseconds: Int, playing: Bool) {
        guard isReady, !hasFailed else { return }
        NetworkTiming.mark("seek \(milliseconds) playing \(playing)")
        wantsPlayback = playing
        seekQueue.enqueue(milliseconds)
        updateScanBudget()
        player.pause()
        onStateChanged?()
        drainSeek()
    }

    private func drainSeek() {
        guard isReady, !hasFailed, let request = seekQueue.beginNext() else { return }
        let token = generation
        player.seek(to: CMTime(value: Int64(request.milliseconds), timescale: 1_000),
                    toleranceBefore: .zero, toleranceAfter: .zero) { [weak self] completed in
            Task { @MainActor in
                guard let self, self.generation == token, self.seekQueue.finish(request.id) else { return }
                self.seekTimeout?.cancel(); self.seekTimeout = nil
                if self.seekQueue.pending != nil { self.drainSeek(); return }
                guard completed else { self.fail(ResourceAccessError.temporarilyUnavailable); return }
                NetworkTiming.mark("positioned \(self.positionMS)")
                self.applyIntent()
                self.updateScanBudget()
                self.onStateChanged?()
            }
        }
        seekTimeout?.cancel()
        seekTimeout = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 20_000_000_000)
            guard !Task.isCancelled, let self, self.generation == token,
                  self.seekQueue.active?.id == request.id else { return }
            NetworkTiming.mark("timeout seek")
            self.fail(ResourceAccessError.timedOut, message: InterfaceLocalization.text(
                "跳转播放位置超时。已保留目标位置，可重新连接后继续。"))
        }
    }

    func pause() {
        wantsPlayback = false
        updateScanBudget()
        player.pause()
        onStateChanged?()
    }

    private func applyIntent() {
        guard isReady, !hasFailed, !isSeeking else { return }
        if wantsPlayback { player.rate = rate }
        else { player.pause() }
    }

    func stop() {
        NASReadBudget.shared.end(generation)
        scanSource = nil
        recoveryChoices=[]
        generation = UUID()
        preparation?.cancel(); preparation = nil
        preparationTimeout?.cancel(); preparationTimeout = nil
        seekTimeout?.cancel(); seekTimeout = nil
        seekQueue.invalidate()
        wantsPlayback = false; isReady = false; hasFailed = false; changedFileToken = nil
        status?.invalidate(); status = nil
        notifications.forEach(NotificationCenter.default.removeObserver); notifications.removeAll()
        player.pause(); player.currentItem?.cancelPendingSeeks(); player.replaceCurrentItem(with: nil)
        bridge?.invalidate(); bridge = nil
        verifiedCopy = nil
        clearVerification()
        identityEvidence = nil
    }

    private func fail(_ error: Error, message: String? = nil) {
        guard !hasFailed else { return }
        hasFailed = true; wantsPlayback = false
        clearVerification()
        verifiedCopy = nil
        NASReadBudget.shared.end(generation)
        switch error {
        case ResourceAccessError.resourceChanged, NetworkLoaderFailure.changedResource:
            changedFileToken = UUID()
        default: changedFileToken = nil
        }
        preparation?.cancel(); preparationTimeout?.cancel(); seekTimeout?.cancel()
        // Retain the latest requested seek until PlayerController saves the recovery
        // target; cancel callbacks may return asynchronously after this notification.
        NetworkTiming.mark(changedFileToken == nil ? "error" : "changed")
        onFailure?(message ?? Self.failureMessage(error))
        seekQueue.invalidate()
        player.pause(); player.currentItem?.cancelPendingSeeks(); bridge?.invalidate()
        onStateChanged?()
    }

    static func failureMessage(_ error: Error) -> String {
        switch error {
        case ResourceAccessError.authorizationRequired:
            return InterfaceLocalization.text("网络来源需要重新登录，请在设置中检查账号后重新连接。")
        case ResourceAccessError.permissionDenied:
            return InterfaceLocalization.text("没有读取此文件的权限，请检查共享权限。")
        case ResourceAccessError.notFound:
            return InterfaceLocalization.text("网络文件已移动或不存在，当前音轨和位置已保留。")
        case ResourceAccessError.resourceChanged, NetworkLoaderFailure.changedResource:
            return InterfaceLocalization.text("网络文件信息或来源与原记录不一致。请核对当前文件，原播放位置已保留。")
        case ResourceAccessError.timedOut:
            return InterfaceLocalization.text("连接共享或核对网络文件超时。请检查连接后重试，原播放位置已保留。")
        default:
            // SDK errors can contain URLs/paths/credentials. Do not surface their raw text.
            return InterfaceLocalization.text("网络音频暂时无法播放，当前位置已保留，可检查连接后重试。")
        }
    }

    deinit {
        NASReadBudget.shared.end(generation)
        preparation?.cancel(); preparationTimeout?.cancel(); seekTimeout?.cancel()
        status?.invalidate(); playbackStatus?.invalidate()
        notifications.forEach(NotificationCenter.default.removeObserver)
        bridge?.invalidate()
    }
}
