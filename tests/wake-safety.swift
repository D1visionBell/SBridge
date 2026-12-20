import Foundation

// WakeDecision (VoIP push) is gone with PushKit; RecentAudioKeys remains in WakeSafety.swift
// and is what this check covers now.
@main
struct WakeSafetyChecks {
    static func main() {
        var keys = RecentAudioKeys()
        let first = Data(repeating: 1, count: 32)
        precondition(!keys.contains(first))
        keys.record(first)
        keys.record(Data(repeating: 2, count: 32))
        precondition(keys.contains(first))
        for value in 0..<300 { var digest = Data(repeating: 0, count: 32); digest[0] = UInt8(value >> 8); digest[1] = UInt8(value & 0xff); digest[2] = 0xAB; keys.record(digest) }
        precondition(!keys.contains(first))
        print("Recent audio key checks passed.")
    }
}
