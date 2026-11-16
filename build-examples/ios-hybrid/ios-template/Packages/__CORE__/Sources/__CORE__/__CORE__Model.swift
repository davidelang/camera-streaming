import Foundation
import Observation

/// One entry of the list (replace with the Android app's model types).
public struct Item: Identifiable, Equatable, Sendable {
  public let id: UUID
  public var title: String

  public init(id: UUID = UUID(), title: String) {
    self.id = id
    self.title = title
  }
}

/// Screen state, like an Android ViewModel. @Observable works on Linux too, so it is tested there.
@MainActor
@Observable
public final class __CORE__Model {
  public private(set) var items: [Item] = []

  public init() {}

  public func add(title: String) {
    let trimmed = title.trimmingCharacters(in: .whitespaces)
    guard !trimmed.isEmpty else { return }
    items.append(Item(title: trimmed))
  }
}
