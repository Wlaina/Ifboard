import SwiftUI

/// iOS 16 起用 `NavigationStack`；iPadOS / iOS 15 没有它，退回 `NavigationView`
struct CompatNavigationStack<Content: View>: View {
    @ViewBuilder let content: () -> Content

    var body: some View {
        if #available(iOS 16.0, *) {
            NavigationStack(root: content)
        } else {
            NavigationView(content: content)
                .navigationViewStyle(.stack)
        }
    }
}
