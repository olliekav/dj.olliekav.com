import Foundation
import Testing
@testable import MixKit

@MainActor
@Suite("MixLibrary")
struct MixLibraryTests {
    static func mix(_ n: Int, genre: String? = nil) -> Mix {
        Mix(id: n, urn: "soundcloud:tracks:\(n)", number: n, slug: "ok-sessions-\(n)", title: "OK Sessions #\(n)",
            genre: genre, durationMs: 1000, permalinkUrl: URL(string: "https://soundcloud.com/x")!,
            theme: Theme(background: "#000000", foreground: "#FFFFFF", accent: "#FFFFFF", dark: true))
    }

    let mixes = [mix(1, genre: "House"), mix(2, genre: "Techno"), mix(12, genre: "Deep House"), mix(21)]

    @Test func loadsInSessionOrder() async {
        let library = MixLibrary { [mixes] in mixes.reversed() }
        #expect(library.state == .idle)
        await library.refresh()
        #expect(library.state == .loaded)
        #expect(library.inOrder.map(\.number) == [1, 2, 12, 21])
    }

    @Test func keepsLoadedMixesWhenARefreshFails() async {
        final class Flaky: @unchecked Sendable { var fail = false }
        let flaky = Flaky()
        let library = MixLibrary { [mixes] in
            if flaky.fail { throw URLError(.notConnectedToInternet) }
            return mixes
        }
        await library.refresh()
        flaky.fail = true
        await library.refresh()
        #expect(library.mixes.count == 4)
        if case .failed = library.state {} else { Issue.record("expected failure state") }
    }

    static func defaults() -> UserDefaults {
        let name = "MixLibraryTests-\(UUID().uuidString)"
        return UserDefaults(suiteName: name)!
    }

    @Test func sortsLatestFirstByDefaultAndRemembersTheChoice() async {
        let defaults = Self.defaults()
        let library = MixLibrary(defaults: defaults) { [mixes] in mixes }
        await library.refresh()
        #expect(library.order == .newest)
        #expect(library.sorted.map(\.number) == [21, 12, 2, 1])
        #expect(library.search("house").map(\.number) == [12, 1])
        library.order = .oldest
        #expect(library.sorted.map(\.number) == [1, 2, 12, 21])
        #expect(MixLibrary(defaults: defaults) { [] }.order == .oldest)
    }

    @Test func searchesByNumberTitleAndGenre() async {
        let library = MixLibrary(defaults: Self.defaults()) { [mixes] in mixes }
        library.order = .oldest
        await library.refresh()
        #expect(library.search("").map(\.number) == [1, 2, 12, 21])
        #expect(library.search("#1").map(\.number) == [1, 12])
        #expect(library.search("2").map(\.number) == [2, 21])
        #expect(library.search("house").map(\.number) == [1, 12])
        #expect(library.search("Sessions #21").map(\.number) == [21])
    }

    @Test func matchesWhatWasSaidToSiri() async {
        let library = MixLibrary(defaults: Self.defaults()) { [mixes] in mixes }
        library.order = .oldest
        await library.refresh()
        #expect(library.spokenMatches("OK Sessions 12").map(\.number) == [12])
        #expect(library.spokenMatches("session number twelve").map(\.number) == [12])
        #expect(library.spokenMatches("twenty one").map(\.number) == [21])
        #expect(library.spokenMatches("twenty-one").map(\.number) == [21])
        #expect(library.spokenMatches("the latest one").map(\.number) == [21])
        #expect(library.spokenMatches("deep house").map(\.number) == [12])
        #expect(library.spokenMatches("techno mix").map(\.number) == [2])
        #expect(library.spokenMatches("O:K Sessions").isEmpty)
        #expect(library.spokenMatches("session 99").isEmpty)
    }

    @Test func usesTheAPI() async {
        let client = StubClient()
        client.responses["https://example.test/api/mixes"] = (200, try! Fixtures.mixesData)
        let library = MixLibrary(api: MixAPI(baseURL: URL(string: "https://example.test")!, client: client))
        await library.refresh()
        #expect(library.mixes.count == 2)
    }
}
