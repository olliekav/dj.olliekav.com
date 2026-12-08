import Foundation
import Observation

/// The list of mixes: loading, refreshing, sorting and searching.
@MainActor
@Observable
public final class MixLibrary {
    public enum State: Equatable {
        case idle
        case loading
        case loaded
        case failed(String)
    }

    /// Which end of the list comes first; kept between launches.
    public enum Order: String, CaseIterable, Sendable {
        case newest
        case oldest

        public var title: String { self == .newest ? "Latest first" : "Oldest first" }
        public var toggled: Order { self == .newest ? .oldest : .newest }
    }

    public private(set) var mixes: [Mix] = []
    public private(set) var state: State = .idle
    public var order: Order {
        didSet { defaults.set(order.rawValue, forKey: Self.orderKey) }
    }

    @ObservationIgnored private let load: @Sendable () async throws -> [Mix]
    @ObservationIgnored private let defaults: UserDefaults
    private static let orderKey = "library.order"

    public init(defaults: UserDefaults = .standard, load: @escaping @Sendable () async throws -> [Mix]) {
        self.load = load
        self.defaults = defaults
        order = defaults.string(forKey: Self.orderKey).flatMap(Order.init(rawValue:)) ?? .newest
    }

    public convenience init(api: MixAPI, defaults: UserDefaults = .standard) {
        self.init(defaults: defaults, load: { try await api.mixes() })
    }

    /// Loads the mixes; on failure keeps any already loaded.
    public func refresh() async {
        if mixes.isEmpty { state = .loading }
        do {
            mixes = try await load()
            state = .loaded
        } catch {
            state = .failed(error.localizedDescription)
        }
    }

    /// In session order, #1 first, as on the website.
    public var inOrder: [Mix] { mixes.sorted { $0.number < $1.number } }

    /// In the chosen order: latest or oldest first.
    public var sorted: [Mix] { order == .newest ? inOrder.reversed() : inOrder }

    /// Matches "#12" or "12" to the session number, otherwise title and genre; in the chosen order.
    public func search(_ query: String) -> [Mix] {
        let trimmed = query.trimmingCharacters(in: .whitespaces)
        let inOrder = sorted
        guard !trimmed.isEmpty else { return inOrder }
        let digits = trimmed.hasPrefix("#") ? String(trimmed.dropFirst()) : trimmed
        if let number = Int(digits) {
            return inOrder.filter { String($0.number).hasPrefix(String(number)) }
        }
        return inOrder.filter {
            $0.title.localizedStandardContains(trimmed) || ($0.genre?.localizedStandardContains(trimmed) ?? false)
        }
    }

    /// Mixes for what was said to Siri: "session 12", "number twelve", "the latest one", "techno".
    /// A number finds that session; "latest" or "newest" the latest; otherwise title and genre.
    /// Empty for nothing in particular ("play O:K Sessions"), so the caller can pick.
    public func spokenMatches(_ phrase: String) -> [Mix] {
        let words = phrase.lowercased()
            .components(separatedBy: CharacterSet.alphanumerics.inverted)
            .filter { !$0.isEmpty && !Self.fillerWords.contains($0) }
        guard !words.isEmpty else { return [] }
        if words.contains(where: { $0 == "latest" || $0 == "newest" || $0 == "new" }) {
            return Array(inOrder.suffix(1))
        }
        if let number = Self.number(in: words) {
            return mixes.filter { $0.number == number }
        }
        return search(words.joined(separator: " "))
    }

    private static let fillerWords: Set<String> = [
        "o", "k", "ok", "okay", "session", "sessions", "mix", "mixes", "number", "no", "the", "a", "on", "play", "please",
    ]

    /// Digits ("12") or words ("twelve", "twenty one", "a hundred and five"); nil if any word isn't part of a number.
    private static func number(in words: [String]) -> Int? {
        if let digits = words.compactMap(Int.init).first { return digits }
        var total = 0
        var current = 0
        var sawNumber = false
        for word in words {
            if let value = numberWords[word] {
                current += value
            } else if word == "hundred" {
                current = max(current, 1) * 100
            } else if word == "and" {
                continue
            } else {
                return nil
            }
            sawNumber = true
        }
        total += current
        return sawNumber ? total : nil
    }

    private static let numberWords: [String: Int] = {
        let units = ["zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve",
                     "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen"]
        let tens = ["twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety"]
        var words = Dictionary(uniqueKeysWithValues: units.enumerated().map { ($1, $0) })
        for (index, word) in tens.enumerated() { words[word] = (index + 2) * 10 }
        return words
    }()
}
