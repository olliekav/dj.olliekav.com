import CarPlay
import MixKit
import PlayerKit

/// CarPlay: Shuffle All, the sessions (latest or oldest first) and the system Now Playing screen.
/// Playback state is shared with the phone through AppModel.
@MainActor
final class CarPlaySceneDelegate: UIResponder, CPTemplateApplicationSceneDelegate {
    private var interfaceController: CPInterfaceController?
    private var observation: Task<Void, Never>?
    private var artwork: [Int: UIImage] = [:]

    func templateApplicationScene(
        _ scene: CPTemplateApplicationScene,
        didConnect interfaceController: CPInterfaceController
    ) {
        self.interfaceController = interfaceController
        let model = AppModel.shared
        let list = CPListTemplate(title: "O:K Sessions", sections: [])
        list.tabImage = UIImage(systemName: "square.grid.2x2.fill")
        list.emptyViewTitleVariants = ["Loading sessions…"]
        interfaceController.setRootTemplate(list, animated: false, completion: nil)

        // Now Playing: previous and next mix around play/pause, rather than the system's ±15s,
        // which move to the row below with shuffle
        NowPlaying.showsSkipButtons(false)
        CPNowPlayingTemplate.shared.updateNowPlayingButtons([
            Self.button("gobackward.15") { model.player.skip(by: -NowPlaying.skipInterval) },
            CPNowPlayingShuffleButton { _ in model.toggleShuffle() },
            Self.button("goforward.15") { model.player.skip(by: NowPlaying.skipInterval) },
        ])

        // Keep the list in step with the library and what's playing
        observation = Task { [weak self] in
            if model.library.mixes.isEmpty { await model.library.refresh() }
            while !Task.isCancelled {
                await withCheckedContinuation { continuation in
                    withObservationTracking {
                        self?.update(list, model: model)
                    } onChange: {
                        continuation.resume()
                    }
                }
            }
        }
    }

    func templateApplicationScene(
        _ scene: CPTemplateApplicationScene,
        didDisconnectInterfaceController interfaceController: CPInterfaceController
    ) {
        observation?.cancel()
        self.interfaceController = nil
        // Back to ±15s on the phone's lock screen
        NowPlaying.showsSkipButtons(true)
    }

    private static func button(_ symbol: String, action: @escaping @MainActor () -> Void) -> CPNowPlayingImageButton {
        CPNowPlayingImageButton(image: UIImage(systemName: symbol)!) { _ in
            MainActor.assumeIsolated { action() }
        }
    }

    private func update(_ list: CPListTemplate, model: AppModel) {
        // The empty view can't hold a button, so a failure shows a row to try again instead
        if case .failed(let message) = model.library.state, model.library.mixes.isEmpty {
            list.trailingNavigationBarButtons = []
            list.updateSections([
                CPListSection(items: [retryItem(message, model: model)], header: "Couldn't load sessions", sectionIndexTitle: nil)
            ])
            return
        }
        // Flips between latest and oldest first, shared with the phone
        let order = model.library.order
        list.trailingNavigationBarButtons = [
            CPBarButton(title: order.toggled.title) { _ in model.library.order = order.toggled }
        ]

        let shuffle = CPListItem(
            text: "Shuffle All",
            detailText: model.player.isShuffled ? "Shuffle is on" : nil,
            image: UIImage(systemName: "shuffle")
        )
        shuffle.handler = { [weak self] _, completion in
            model.shuffleAll(openingPlayer: false)
            self?.showNowPlaying()
            completion()
        }

        let currentID = model.player.current?.id
        let items = model.library.sorted.map { mix in
            let item = CPListItem(
                text: mix.title,
                detailText: [mix.genre, Formatting.time(mix.duration)].compactMap { $0 }.joined(separator: " · "),
                image: image(for: mix)
            )
            item.isPlaying = mix.id == currentID
            item.playingIndicatorLocation = .trailing
            item.handler = { [weak self] _, completion in
                model.play(mix)
                self?.showNowPlaying()
                completion()
            }
            return item
        }
        // Nothing at all until the mixes load, so the empty view shows meanwhile
        list.updateSections(items.isEmpty ? [] : [
            CPListSection(items: [shuffle]),
            CPListSection(items: items, header: order.title, sectionIndexTitle: nil),
        ])
    }

    /// Loads the sessions again; the list goes back to "Loading sessions…" meanwhile.
    private func retryItem(_ message: String, model: AppModel) -> CPListItem {
        let item = CPListItem(text: "Try Again", detailText: message, image: UIImage(systemName: "arrow.clockwise"))
        item.handler = { _, completion in
            Task { await model.library.refresh() }
            completion()
        }
        return item
    }

    private func image(for mix: Mix) -> UIImage? {
        if let cached = artwork[mix.id] { return cached }
        let image = MixArtwork.image(for: mix, size: CPListItem.maximumImageSize.width * 3)
        artwork[mix.id] = image
        return image
    }

    private func showNowPlaying() {
        guard let interfaceController, interfaceController.topTemplate !== CPNowPlayingTemplate.shared else { return }
        interfaceController.pushTemplate(CPNowPlayingTemplate.shared, animated: true, completion: nil)
    }
}
