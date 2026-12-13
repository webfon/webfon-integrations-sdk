import SwiftUI
import Webfon

/// A provider of Webfon's test environment (webfon.dev), the "Webfon Demo" widget: the native socket opens while its Engage is on.
let providerId = "01a20ee5-c614-78a7-806b-5840c594081a"

@main
struct ExampleApp: App {
    init() {
        Webfon.domain = "webfon.dev"
        Webfon.start(providerId: providerId)
        Webfon.onEvent { name, payload in print("Webfon event:", name, payload ?? [:]) }
    }

    var body: some Scene {
        WindowGroup {
            NavigationView {
                List {
                    NavigationLink("Products") { Screen(title: "Products", path: "products") }
                    NavigationLink("Orders") { Screen(title: "Orders", path: "orders") }
                    Button("Sign out of Webfon") { Webfon.logout() }
                }
                .navigationTitle("Webfon example")
                .toolbar { Button("Open") { Webfon.open() } }
                .onAppear { Webfon.setScreen(title: "Home", url: URL(string: "https://example.com/")) }
            }
            .navigationViewStyle(.stack)
        }
    }
}

struct Screen: View {
    let title: String
    let path: String

    var body: some View {
        Button("Talk to us") { Webfon.open() }
            .navigationTitle(title)
            .onAppear { Webfon.setScreen(title: title, url: URL(string: "https://example.com/\(path)")) }
    }
}
