import Foundation

/// Extracts a YouTube video id from whatever the user pasted (port of `backend/services/youtube.py`).
public enum YouTubeLink {
    public static let appID = "youtube.leanback.v4"
    private static let pathPrefixes: Set<String> = ["shorts", "embed", "live", "v", "e"]

    /// The 11-character video id, or nil. Accepts a bare id, any youtube.com / youtu.be / m. / music. /
    /// shorts / live / embed link, and text that merely contains a link (like the share sheet copies).
    public static func videoID(from text: String?) -> String? {
        let text = (text ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        if isVideoID(text) { return text }

        guard let match = text.firstMatch(of: urlInText) else { return nil }
        var link = String(match.output)
        if !link.contains("://") { link = "https://" + link }
        guard let components = URLComponents(string: link) else { return nil }
        let host = (components.host ?? "").lowercased()

        let candidate: String?
        if host == "youtu.be" || host.hasSuffix(".youtu.be") {
            candidate = components.path.split(separator: "/").first.map(String.init)
        } else if let v = components.queryItems?.first(where: { $0.name == "v" })?.value, !v.isEmpty {
            candidate = v
        } else {
            let parts = components.path.split(separator: "/").map(String.init)
            candidate = parts.count >= 2 && pathPrefixes.contains(parts[0].lowercased()) ? parts[1] : nil
        }
        guard let candidate, isVideoID(candidate) else { return nil }
        return candidate
    }

    /// The YouTube TV app ignores a bare contentId; it plays a /tv?v= link passed as contentTarget.
    public static func launchParams(videoID: String) -> JSONValue {
        ["contentTarget": .string("https://www.youtube.com/tv?v=\(videoID)")]
    }

    static func isVideoID(_ s: String) -> Bool {
        s.wholeMatch(of: videoIDPattern) != nil
    }

    nonisolated(unsafe) private static let videoIDPattern = /[A-Za-z0-9_-]{11}/
    nonisolated(unsafe) private static let urlInText =
        /(?i)(?:https?:\/\/)?(?:[\w-]+\.)*(?:youtube\.com|youtu\.be|youtube-nocookie\.com)\/\S*/
}
