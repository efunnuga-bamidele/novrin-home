import CryptoKit
import Foundation

public enum PairingCode {
    /// The ten characters in capitals; case, spaces and dashes do not matter, and O, I and L are read as digits.
    public static func normalise(_ typed: String) -> String? {
        var code = ""
        for c in typed {
            if c.isWhitespace || "-\u{2010}\u{2011}\u{2012}\u{2013}\u{2014}\u{2212}".contains(c) { continue }
            guard c.isASCII else { return nil }
            switch c.uppercased() { case "O": code += "0"; case "I", "L": code += "1"; case let u: code += u }
        }
        return code.count == 10 && code.allSatisfy({ "0123456789ABCDEFGHJKMNPQRSTVWXYZ".contains($0) }) ? code : nil
    }
}

public enum Proof {
    public static func app(code: String, fingerprint: String, name: String) -> String { make(code, "novrin-home-pair-v1|\(fingerprint)|\(name)").map { String(format: "%02x", $0) }.joined() }
    public static func serverIsRight(_ proof: String, code: String, fingerprint: String, token: String) -> Bool {
        let want = make(code, "novrin-home-server-v1|\(fingerprint)|\(token)").map { String(format: "%02x", $0) }.joined()
        return want.utf8.count == proof.utf8.count && zip(want.utf8, proof.utf8).reduce(0) { $0 | ($1.0 ^ $1.1) } == 0
    }
    private static func make(_ code: String, _ message: String) -> HMAC<SHA256>.MAC { HMAC<SHA256>.authenticationCode(for: Data(message.utf8), using: SymmetricKey(data: Data(code.utf8))) }
}

/// Where a server is: an address or a name, and a port.
public struct ServerAddress: Codable, Hashable, Sendable {
    public let host: String
    public let port: Int
    public init?(host: String, port: Int) {
        let host = host.lowercased()
        guard (1...65535).contains(port), Self.isSound(host) else { return nil }
        self.host = host
        self.port = port
    }
    /// What people type: `10.66.0.1`, `server.local:8686`, `https://10.66.0.1:8686/`, `[fd00::1]:8686`, `fd00::1`.
    public init?(typed: String) {
        var t = typed.trimmingCharacters(in: .whitespacesAndNewlines)
        if let r = t.range(of: "https://", options: [.anchored, .caseInsensitive]) { t.removeSubrange(r) }
        if t.hasSuffix("/") { t.removeLast() }
        var port = "8686"
        if t.hasPrefix("[") {
            guard let end = t.firstIndex(of: "]") else { return nil }
            let rest = t[t.index(after: end)...]
            guard rest.isEmpty || rest.hasPrefix(":") else { return nil }
            if !rest.isEmpty { port = String(rest.dropFirst()) }
            t = String(t[t.index(after: t.startIndex)..<end])
            guard t.contains(":") else { return nil }
        } else if t.filter({ $0 == ":" }).count == 1, let colon = t.firstIndex(of: ":") {
            port = String(t[t.index(after: colon)...])
            t = String(t[..<colon])
        }
        guard let p = Self.number(port) else { return nil }
        self.init(host: t, port: p)
    }
    static func number(_ s: String) -> Int? { s.count <= 5 && !s.isEmpty && s.allSatisfy({ $0.isASCII && $0.isNumber }) ? Int(s) : nil }

    private static func isSound(_ host: String) -> Bool {
        guard !host.isEmpty, host.utf8.count <= 253 else { return false }
        if host.contains(":") {
            let parts = host.split(separator: "%", omittingEmptySubsequences: false)
            var a = in6_addr()
            guard parts.count <= 2, inet_pton(AF_INET6, String(parts[0]), &a) == 1 else { return false }
            return parts.count == 1 || (!parts[1].isEmpty && parts[1].allSatisfy { $0.isASCII && ($0.isLetter || $0.isNumber) })
        }
        let labels = host.split(separator: ".", omittingEmptySubsequences: false)
        guard labels.allSatisfy({ !$0.isEmpty && $0.count <= 63 && !$0.hasPrefix("-") && !$0.hasSuffix("-") && $0.allSatisfy { $0.isASCII && ($0.isLetter || $0.isNumber || $0 == "-") } }) else { return false }
        // "2130706433" and "0x7f.1" are addresses in disguise
        guard labels.last!.first!.isNumber else { return true }
        var a = in_addr()
        return inet_pton(AF_INET, host, &a) == 1
    }
    func url(_ path: String) -> URL { URL(string: "https://\(host.contains(":") ? "[\(host.replacingOccurrences(of: "%", with: "%25"))]" : host):\(port)/api/v1/\(path)")! }
    public var label: String { (host.contains(":") ? "[\(host)]" : host) + (port == 8686 ? "" : ":\(port)") }
    /// macOS lets apps use an own certificate only on private addresses, short names and names in `.local`.
    public var isFullName: Bool { host.contains(".") && !host.contains(":") && !host.hasSuffix(".local") && !host.last!.isNumber }
}

/// `novrinhome://pair?h=…&p=…&f=…&c=…`
public struct PairLink: Equatable, Sendable {
    public let address: ServerAddress
    public let fingerprint, code: String
    public init?(_ text: String) {
        let text = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard text.utf8.count <= 600, let u = URLComponents(string: text), u.scheme?.lowercased() == "novrinhome", u.host?.lowercased() == "pair",
              u.path.isEmpty || u.path == "/", u.user == nil, u.password == nil, u.port == nil, u.fragment == nil else { return nil }
        var found: [String: String] = [:]
        for q in u.queryItems ?? [] where ["h", "p", "f", "c"].contains(q.name) {
            guard found[q.name] == nil else { return nil }
            found[q.name] = q.value ?? ""
        }
        guard let h = found["h"], let p = found["p"].flatMap(ServerAddress.number), let a = ServerAddress(host: h, port: p),
              let f = found["f"]?.lowercased(), f.utf8.count == 64, f.allSatisfy({ "0123456789abcdef".contains($0) }), let c = found["c"].flatMap(PairingCode.normalise) else { return nil }
        address = a
        fingerprint = f
        code = c
    }
}
