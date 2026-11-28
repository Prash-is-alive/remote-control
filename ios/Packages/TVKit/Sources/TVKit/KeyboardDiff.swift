/// Live typing: what to send so the TV's text field matches the phone's (port of `sync()` in
/// `frontend/js/features/keyboard.js`). Compares Unicode scalars, like JavaScript's `[...string]`:
/// keep the common prefix, delete the rest of the old text, insert the rest of the new.
public struct KeyboardEdit: Sendable, Equatable {
    public var delete: Int
    public var insert: String

    public init(delete: Int, insert: String) {
        self.delete = delete
        self.insert = insert
    }

    public var isEmpty: Bool { delete == 0 && insert.isEmpty }

    public static func between(_ old: String, _ new: String) -> KeyboardEdit {
        let a = Array(old.unicodeScalars)
        let b = Array(new.unicodeScalars)
        var same = 0
        while same < a.count, same < b.count, a[same] == b[same] { same += 1 }
        var inserted = String.UnicodeScalarView()
        inserted.append(contentsOf: b[same...])
        return KeyboardEdit(delete: a.count - same, insert: String(inserted))
    }
}
