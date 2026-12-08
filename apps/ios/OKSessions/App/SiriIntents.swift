import Intents
import MixKit
import PlayerKit
import UIKit

/// "Hey Siri, play session 12 on O:K Sessions", in CarPlay or anywhere else. Siri passes what
/// was asked for as the media name or genre; we find the mix and play it in the app.
@MainActor
final class PlayMediaIntentHandler: NSObject, @preconcurrency INPlayMediaIntentHandling {
    func resolveMediaItems(for intent: INPlayMediaIntent) async -> [INPlayMediaMediaItemResolutionResult] {
        // Siri can launch the app in the background, before the list has loaded
        if AppModel.shared.library.mixes.isEmpty { await AppModel.shared.library.refresh() }
        let found = Self.mixes(for: intent).map(Self.item)
        guard !found.isEmpty else {
            return [.unsupported(forReason: .unsupportedMediaType)]
        }
        return INPlayMediaMediaItemResolutionResult.successes(with: Array(found.prefix(1)))
    }

    func handle(intent: INPlayMediaIntent) async -> INPlayMediaIntentResponse {
        let played: Bool = {
            let model = AppModel.shared
            let shuffled = intent.playShuffled ?? false
            let requested = intent.mediaItems?.first?.identifier.flatMap(Self.number(from:))
                .flatMap { number in model.library.mixes.first { $0.number == number } }
            // "Shuffle O:K Sessions": everything, in a random order
            let askedForNothing = intent.mediaSearch?.mediaName == nil && intent.mediaSearch?.genreNames == nil
            if shuffled && askedForNothing {
                model.shuffleAll(openingPlayer: false)
            } else if let mix = requested ?? Self.mixes(for: intent).first {
                if shuffled { model.player.setShuffle(true) }
                model.play(mix)
            }
            return model.player.current != nil
        }()
        return INPlayMediaIntentResponse(code: played ? .success : .failure, userActivity: nil)
    }

    /// What was asked for; the latest mix for nothing in particular ("play O:K Sessions").
    private static func mixes(for intent: INPlayMediaIntent) -> [Mix] {
        let library = AppModel.shared.library
        let search = intent.mediaSearch
        let phrase = [search?.mediaName, search?.genreNames?.joined(separator: " "), search?.albumName]
            .compactMap { $0 }.joined(separator: " ")
        let words = phrase.lowercased().components(separatedBy: CharacterSet.alphanumerics.inverted).filter { !$0.isEmpty }
        let nothingInParticular = words.allSatisfy(appNameWords.contains)
        return nothingInParticular ? Array(library.inOrder.suffix(1)) : library.spokenMatches(phrase)
    }

    private static let appNameWords: Set<String> = ["o", "k", "ok", "okay", "session", "sessions", "mix", "mixes", "music", "something"]

    private static func item(_ mix: Mix) -> INMediaItem {
        let artwork = MixArtwork.image(for: mix, size: 300)?.pngData().map { INImage(imageData: $0) }
        return INMediaItem(identifier: "mix:\(mix.number)", title: mix.title, type: .music, artwork: artwork, artist: NowPlaying.artist)
    }

    private static func number(from identifier: String) -> Int? {
        identifier.hasPrefix("mix:") ? Int(identifier.dropFirst(4)) : nil
    }
}
