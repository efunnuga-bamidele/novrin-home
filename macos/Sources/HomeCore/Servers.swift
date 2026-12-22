import Foundation
import NovrinKit
import os
import Security

/// A server this Mac is paired with. Its token is not here but in the `TokenStore`.
struct SavedServer: Codable, Sendable, Equatable {
    let id: UUID
    var name: String
    var address: ServerAddress
    var fingerprint: String
}

/// What is known about a server from last time, in its own file.
struct Remembered: Codable, Sendable, Equatable {
    var status: Status?
    /// By the clock of this Mac.
    var reached: Date?
    /// Alerts up to this one were told, or were there before pairing.
    var highestAlert: Int?
    /// These were over before anybody was told.
    var passedAlerts: [Int]?
}

public protocol TokenStore: Sendable {
    func token(for server: UUID) throws -> String?
    func save(_ token: String, for server: UUID) throws
    func remove(for server: UUID) throws
}

public final class MemoryTokens: TokenStore {
    private let all = OSAllocatedUnfairLock<[UUID: String]>(initialState: [:])
    public init() {}
    public func token(for server: UUID) -> String? { all.withLock { $0[server] } }
    public func save(_ token: String, for server: UUID) { all.withLock { $0[server] = token } }
    public func remove(for server: UUID) { all.withLock { $0[server] = nil } }
}

/// The login keychain. The newer "data protection" one needs a team's signature, which this app does not have.
public struct KeychainTokens: TokenStore {
    public init() {}
    private func item(_ server: UUID) -> [CFString: Any] { [kSecClass: kSecClassGenericPassword, kSecAttrService: "org.novrin.home.mac", kSecAttrAccount: server.uuidString] }
    public func token(for server: UUID) throws -> String? {
        var found: CFTypeRef?
        let result = SecItemCopyMatching(item(server).merging([kSecReturnData: true, kSecMatchLimit: kSecMatchLimitOne]) { $1 } as CFDictionary, &found)
        if result == errSecItemNotFound { return nil }
        guard result == errSecSuccess, let data = found as? Data else { throw Problem.keychain }
        return String(decoding: data, as: UTF8.self)
    }
    public func save(_ token: String, for server: UUID) throws {
        try remove(for: server)
        let new = item(server).merging([kSecAttrLabel: "Novrin Home", kSecAttrAccessible: kSecAttrAccessibleWhenUnlockedThisDeviceOnly, kSecAttrSynchronizable: false, kSecValueData: Data(token.utf8)]) { $1 }
        guard SecItemAdd(new as CFDictionary, nil) == errSecSuccess else { throw Problem.keychain }
    }
    public func remove(for server: UUID) throws {
        guard [errSecSuccess, errSecItemNotFound].contains(SecItemDelete(item(server) as CFDictionary)) else { throw Problem.keychain }
    }
}
