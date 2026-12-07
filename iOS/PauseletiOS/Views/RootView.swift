import SwiftUI
import StoreKit
import ReminderCore

struct RootView: View {
    @EnvironmentObject private var model: AppModel
    /// The App Store's own rating sheet. It may show nothing: the system
    /// allows three a year, and none if the person turned them off.
    @Environment(\.requestReview) private var requestReview

    var body: some View {
        TabView {
            NavigationStack { ReminderListView() }
                .tabItem { Label("Reminders", systemImage: "bell.badge") }

            NavigationStack { HistoryView() }
                .tabItem { Label("History", systemImage: "chart.bar") }

            NavigationStack { SettingsScreen() }
                .tabItem { Label("Settings", systemImage: "gearshape") }

            NavigationStack { AboutScreen() }
                .tabItem { Label("About", systemImage: "info.circle") }
        }
        .overlay(alignment: .top) {
            if let card = model.subtleCard {
                SubtleCardView(item: card) { completed in
                    model.acknowledgeSubtle(completed: completed)
                }
                .id(card.id)
                .transition(.move(edge: .top).combined(with: .opacity))
            }
        }
        .fullScreenCover(item: $model.takeover) { item in
            TakeoverView(
                item: item,
                settings: model.engine.settings,
                speech: model.speech
            ) { action, byPerson in
                model.acknowledgeTakeover(item, action: action, byPerson: byPerson)
            }
            // A cover gets a fresh environment; the takeover's coach needs the
            // model (to know when the app leaves the foreground) and the
            // shared synthesizer handed to it explicitly.
            .environmentObject(model)
            .environmentObject(model.engine)
            .environmentObject(model.speech)
        }
        .onChange(of: model.ratingRequests) {
            requestReview()
        }
    }
}
