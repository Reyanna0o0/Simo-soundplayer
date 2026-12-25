import SwiftUI

/// Render the real clock except while a drag is supplying a preview.
struct PlaybackTimeline: View {
    @EnvironmentObject private var player: PlayerController
    @State private var scrub = PlaybackScrubSession()
    let horizontalInset: CGFloat
    var video = false

    var body: some View {
        let item = player.currentItem?.id
        let displayed = scrub.displayedPosition(for: item, fallback: player.positionMS)
        let elapsed = SubtitleTime.clock(displayed)
        VStack(spacing: video ? 8 : 4) {
            Slider(
                value: Binding(
                    get: { Double(scrub.displayedPosition(for: item, fallback: player.positionMS)) },
                    set: { value in
                        guard let item, item == player.currentItem?.id, value.isFinite else { return }
                        scrub.change(to: Int(value.rounded()), for: item)
                    }
                ),
                in: 0...Double(max(1, player.durationMS)),
                onEditingChanged: { editing in
                    if editing {
                        if item == player.currentItem?.id { player.prepareForTimelineDrag() }
                        return
                    }
                    guard let item, item == player.currentItem?.id,
                          let commit = scrub.finish(for: item) else { return }
                    player.seek(to: commit.positionMS)
                    DispatchQueue.main.async { scrub.endTurn(commit) }
                }
            )
            .frame(minHeight: video ? nil : 44)
            .tint(video ? .white : (AppTheme.isPurple ? AppTheme.purplePlaybackIndicator : AppTheme.optionalTint))
            .accessibilityIdentifier(video ? "videoProgress" : "playbackSeek")
            .accessibilityLabel(video ? Text("视频进度") : Text("播放进度"))
            .accessibilityValue(Text(verbatim: elapsed))
            .accessibilityAdjustableAction { direction in
                guard item == player.currentItem?.id else { return }
                scrub.cancel()
                switch direction {
                case .increment: player.seek(to: player.positionMS + 5_000)
                case .decrement: player.seek(to: player.positionMS - 5_000)
                @unknown default: break
                }
            }
            .id(item)
            .disabled(player.durationMS <= 0 || player.isLoadingMedia)
            .padding(.horizontal, horizontalInset)

            HStack {
                Text(verbatim: elapsed)
                Spacer()
                Text(SubtitleTime.clock(player.durationMS))
            }
            .font(.caption.monospacedDigit())
            .dynamicTypeSize(...DynamicTypeSize.xxxLarge)
            .foregroundStyle(video ? AnyShapeStyle(Color.white) : AppTheme.secondaryText)
            .padding(.horizontal, horizontalInset + (video ? 0 : 4))
        }
        .onChange(of: item) { _, _ in scrub.cancel() }
        .onDisappear { scrub.cancel() }
    }
}
