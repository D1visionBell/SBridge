import Foundation

/// Keep only digests, including when switching between two concurrent calls.
struct RecentAudioKeys {
    private var digests: [Data] = []

    func contains(_ digest: Data) -> Bool { digests.contains(digest) }

    mutating func record(_ digest: Data) {
        digests.append(digest)
        if digests.count > 256 { digests.removeFirst() }
    }
}
