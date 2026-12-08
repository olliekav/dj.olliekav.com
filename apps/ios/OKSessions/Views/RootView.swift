import MixKit
import SwiftUI

/// The sessions grid (latest or oldest first) with a pull-down search, and a floating mini player.
struct RootView: View {
    @Environment(AppModel.self) private var model
    @Namespace private var transition
    @State private var query = ""
    @State private var isSearching = false

    var body: some View {
        @Bindable var model = model
        @Bindable var library = model.library
        // The header icons are plain, taking the mix's colour only while they're on
        let activeTint = model.player.current?.theme.accentColor ?? .primary
        NavigationStack {
            LibraryContent(mixes: model.library.search(query), isSearching: !query.isEmpty, transition: transition)
                .navigationTitle("O:K Sessions")
                .toolbar(isSearching ? .hidden : .visible, for: .navigationBar)
                .toolbar {
                    ToolbarItem(placement: .topBarTrailing) {
                        NotificationsButton()
                            .tint(model.alerts.isOn ? activeTint : .primary)
                    }
                    ToolbarItem(placement: .topBarTrailing) {
                        Button("Shuffle all", systemImage: "shuffle") { model.shuffleAll() }
                            .disabled(model.library.mixes.isEmpty)
                            .tint(model.player.isShuffled ? activeTint : .primary)
                            .accessibilityIdentifier("shuffle-all")
                    }
                    ToolbarItem(placement: .topBarTrailing) {
                        Menu("Sort", systemImage: "arrow.up.arrow.down") {
                            Picker("Sort", selection: $library.order.animation(.spring(duration: 0.4))) {
                                ForEach(MixLibrary.Order.allCases, id: \.self) { order in
                                    Text(order.title).tag(order)
                                }
                            }
                        }
                        .tint(.primary)
                        .accessibilityIdentifier("sort-button")
                    }
                    ToolbarItem(placement: .topBarTrailing) {
                        Button("Search", systemImage: "magnifyingglass") {
                            withAnimation(.spring(duration: 0.35)) { isSearching = true }
                        }
                        .tint(.primary)
                        .accessibilityIdentifier("search-button")
                    }
                }
                .overlay(alignment: .top) {
                    if isSearching {
                        SearchOverlay(query: $query) {
                            withAnimation(.spring(duration: 0.35)) {
                                isSearching = false
                                query = ""
                            }
                        }
                        .transition(.move(edge: .top).combined(with: .opacity))
                    }
                }
        }
        .safeAreaInset(edge: .bottom) {
            VStack(spacing: 12) {
                if model.alerts.isPromptVisible {
                    NotificationPrompt()
                        .transition(.move(edge: .bottom).combined(with: .opacity))
                }
                if model.player.current != nil {
                    MiniPlayer { model.openPlayer() }
                        .matchedTransitionSource(id: AppModel.miniPlayerSource, in: transition)
                        .transition(.move(edge: .bottom).combined(with: .opacity))
                }
            }
            .padding(.horizontal)
        }
        .animation(.spring(duration: 0.4), value: model.player.current != nil)
        .animation(.spring(duration: 0.4), value: model.alerts.isPromptVisible)
        .fullScreenCover(isPresented: $model.isPlayerPresented) {
            PlayerView()
                .fontDesign(.rounded)
                .navigationTransition(.zoom(sourceID: model.playerSource, in: transition))
        }
        .tint(model.player.current?.theme.accentColor ?? .primary)
    }
}

/// A glass search field over the top of the grid, focused as it appears.
private struct SearchOverlay: View {
    @Binding var query: String
    var close: () -> Void
    @FocusState private var focused: Bool

    var body: some View {
        GlassEffectContainer(spacing: 8) {
            HStack(spacing: 8) {
                HStack(spacing: 8) {
                    Image(systemName: "magnifyingglass")
                        .foregroundStyle(.secondary)
                    TextField("Number, title or genre", text: $query)
                        .focused($focused)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .submitLabel(.search)
                        .accessibilityIdentifier("search-field")
                    if !query.isEmpty {
                        Button("Clear", systemImage: "xmark.circle.fill") { query = "" }
                            .labelStyle(.iconOnly)
                            .foregroundStyle(.secondary)
                    }
                }
                .padding(.horizontal, 16)
                .frame(height: 48)
                .glassEffect(.regular, in: .capsule)

                Button(action: close) {
                    Image(systemName: "xmark")
                        .font(.body.weight(.semibold))
                        .frame(width: 48, height: 48)
                        // Glass inside the button, so it can't take touches meant for it
                        .glassEffect(.regular.interactive(), in: .circle)
                        // The whole circle is tappable, not just the glyph
                        .contentShape(.circle)
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Close search")
                .accessibilityIdentifier("close-search")
            }
        }
        .padding(.horizontal)
        .padding(.top, 8)
        .onAppear { focused = true }
    }
}

/// The grid with loading, empty and error states.
private struct LibraryContent: View {
    @Environment(AppModel.self) private var model
    let mixes: [Mix]
    let isSearching: Bool
    let transition: Namespace.ID

    var body: some View {
        ScrollView {
            MixGridView(mixes: mixes, transition: transition)
        }
        .scrollEdgeEffectStyle(.soft, for: .top)
        .refreshable { await model.library.refresh() }
        .overlay {
            switch model.library.state {
            case .loading where mixes.isEmpty:
                ProgressView()
            case .failed(let message) where mixes.isEmpty:
                ContentUnavailableView {
                    Label("Couldn't load the mixes", systemImage: "wifi.exclamationmark")
                } description: {
                    Text(message)
                } actions: {
                    Button("Try Again") { Task { await model.library.refresh() } }
                        .buttonStyle(.glass)
                }
            case .loaded where mixes.isEmpty && isSearching:
                ContentUnavailableView.search
            default:
                EmptyView()
            }
        }
    }
}

#Preview {
    RootView()
        .environment(AppModel.shared)
}
