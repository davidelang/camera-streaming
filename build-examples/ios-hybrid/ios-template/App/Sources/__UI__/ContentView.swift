import SwiftUI
import __CORE__

public struct ContentView: View {
  @State private var model = __CORE__Model()

  public init() {}

  public var body: some View {
    NavigationStack {
      List(model.items) { item in
        Text(item.title)
      }
      .navigationTitle("__APP__")
      .toolbar {
        Button("Add") { model.add(title: "Item \(model.items.count + 1)") }
      }
    }
  }
}
