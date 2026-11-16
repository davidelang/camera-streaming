import Testing

@testable import __CORE__

@MainActor
@Test func addsTrimmedItems() {
  let model = __CORE__Model()
  model.add(title: "  Oil change ")
  model.add(title: "   ")
  #expect(model.items.map(\.title) == ["Oil change"])
}
