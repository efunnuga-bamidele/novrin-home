import Foundation

/// What can go wrong between this Mac and a server, each with a text for people.
public enum Problem: LocalizedError, Equatable, Sendable {
    case otherCertificate, notReached, localNetworkRefused, fullName
    case tokenRefused, wrongCode, codeExpired, tooManyTries, notHomeNetwork
    /// The other side did not prove that it knows the code.
    case notProven
    /// Something answered, but not in the way a Novrin Home server does.
    case badAnswer
    case newerServer
    /// The server says that something went wrong on its side, perhaps with its own words.
    case serverTrouble(String?)
    case badAddress, badCode
    case keychain, notSaved

    public var text: String {
        switch self {
        case .otherCertificate: "This is not the server you paired with. Nothing was sent to it."
        case .notReached: "The server does not answer. Is it on, and is this Mac on the same network or VPN?"
        case .localNetworkRefused: "macOS does not let Novrin Home use your local network. Allow it in System Settings, Privacy & Security, Local Network."
        case .fullName: "macOS does not allow this name for a home server. Use the address instead, such as 192.168.1.10."
        case .tokenRefused: "The server no longer knows this Mac. Pair again."
        case .wrongCode: "The code is not right."
        case .codeExpired: "The code is too old or was already used. Make a new one on the server."
        case .tooManyTries: "Too many wrong tries. Make a new code on the server."
        case .notHomeNetwork: "The server only answers on the home network or its VPN."
        case .notProven: "What answered does not know the code, so it may not be your server. Nothing was saved."
        case .badAnswer: "Something answered, but not like a Novrin Home server."
        case .newerServer: "The server is newer than this app. Update Novrin Home on this Mac."
        case .serverTrouble(let words): words.map { "The server has a problem: \($0)" } ?? "The server has a problem."
        case .badAddress: "This is not an address. It looks like 192.168.1.10 or server.local."
        case .badCode: "A code has 10 letters and numbers, such as ABCDE-FGHJK."
        case .keychain: "The Keychain did not let Novrin Home keep or read its key for this server."
        case .notSaved: "The list of servers could not be saved on this Mac."
        }
    }
    public var errorDescription: String? { text }
}
