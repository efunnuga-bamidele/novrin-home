import CryptoKit
import Foundation
import Network
import os

/// Decides about the certificate before anything is sent, and collects answers. URLSession calls this on its own threads.
/// The short ways do not fit: `bytes(for:)` does not ask about the certificate here, `data(for:)` has no size limit.
private final class Pin: NSObject, URLSessionDataDelegate, Sendable {
    static let limit = 2_000_000
    struct Answer { let done: CheckedContinuation<(Data, URLResponse?), any Error>; var data = Data(), tooBig = false }

    /// Without one every certificate is refused and only looked at.
    let expected: String?
    /// The last certificate that was refused. URLSession itself only says "cancelled".
    let refused = OSAllocatedUnfairLock<String?>(initialState: nil)
    private let running = OSAllocatedUnfairLock<[Int: Answer]>(initialState: [:])
    init(_ expected: String?) { self.expected = expected }

    func run(_ task: URLSessionDataTask) async throws -> (Data, URLResponse?) {
        try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { done in
                running.withLock { $0[task.taskIdentifier] = Answer(done: done) }
                task.resume()
            }
        } onCancel: { task.cancel() }
    }

    func urlSession(_ session: URLSession, didReceive challenge: URLAuthenticationChallenge, completionHandler: @escaping @Sendable (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
        guard let trust = challenge.protectionSpace.serverTrust else { return completionHandler(.rejectProtectionSpace, nil) }
        guard let leaf = (SecTrustCopyCertificateChain(trust) as? [SecCertificate])?.first else { return completionHandler(.cancelAuthenticationChallenge, nil) }
        let seen = SHA256.hash(data: SecCertificateCopyData(leaf) as Data).map { String(format: "%02x", $0) }.joined()
        if seen == expected { return completionHandler(.useCredential, URLCredential(trust: trust)) }
        refused.withLock { $0 = seen }
        completionHandler(.cancelAuthenticationChallenge, nil)
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest, completionHandler: @escaping @Sendable (URLRequest?) -> Void) { completionHandler(nil) }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        let tooBig = running.withLock { all in
            all[dataTask.taskIdentifier]?.data.append(data)
            guard all[dataTask.taskIdentifier]?.data.count ?? 0 > Self.limit else { return false }
            all[dataTask.taskIdentifier]?.tooBig = true
            return true
        }
        if tooBig { dataTask.cancel() }
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: (any Error)?) {
        guard let a = running.withLock({ $0.removeValue(forKey: task.taskIdentifier) }) else { return }
        if a.tooBig { a.done.resume(throwing: Problem.badAnswer) } else if let error { a.done.resume(throwing: error) } else { a.done.resume(returning: (a.data, task.response)) }
    }
}

/// Talks to one server and accepts only its certificate.
final class Client: Sendable {
    private let address: ServerAddress
    private let token: String?
    private let pin: Pin
    private let session: URLSession

    convenience init(_ address: ServerAddress, fingerprint: String, token: String? = nil, timeout: TimeInterval) { self.init(address, pin: Pin(fingerprint), token: token, timeout: timeout) }
    private init(_ address: ServerAddress, pin: Pin, token: String?, timeout: TimeInterval) {
        let c = URLSessionConfiguration.ephemeral
        c.urlCache = nil
        c.requestCachePolicy = .reloadIgnoringLocalCacheData
        c.httpCookieStorage = nil
        c.httpShouldSetCookies = false
        c.urlCredentialStorage = nil
        c.connectionProxyDictionary = [:]
        c.waitsForConnectivity = false
        c.timeoutIntervalForRequest = timeout
        c.timeoutIntervalForResource = timeout * 2
        self.address = address
        self.token = token
        self.pin = pin
        session = URLSession(configuration: c, delegate: pin, delegateQueue: nil)
    }
    deinit { session.invalidateAndCancel() }

    /// The certificate a server shows. The connection ends there, before anything is asked.
    static func fingerprint(of address: ServerAddress, timeout: TimeInterval) async throws -> String {
        let client = Client(address, pin: Pin(nil), token: nil, timeout: timeout)
        do { _ = try await client.ask("hello") } catch Problem.otherCertificate {}
        guard let seen = client.pin.refused.withLock({ $0 }) else { throw Problem.badAnswer }
        return seen
    }

    func hello() async throws {
        let h = try await Answers.decode(Hello.self, ask("hello"))
        guard h.app == "novrin-home", h.api >= 1 else { throw Problem.badAnswer }
        guard h.api == 1 else { throw Problem.newerServer }
    }
    func pair(code: String, fingerprint: String, name: String) async throws -> PairAnswer {
        let a = try await Answers.decode(PairAnswer.self, ask("pair", ["name": name, "proof": Proof.app(code: code, fingerprint: fingerprint, name: name)]))
        guard Proof.serverIsRight(a.proof, code: code, fingerprint: fingerprint, token: a.token) else { throw Problem.notProven }
        guard !a.token.isEmpty, a.token.allSatisfy({ $0.isASCII && ($0.isLetter || $0.isNumber || $0 == "-" || $0 == "_") }) else { throw Problem.badAnswer }
        return a
    }
    func status() async throws -> Status { try await Answers.decode(Status.self, ask("status")) }
    func history(hours: Int) async throws -> History { try await Answers.decode(History.self, ask("history?hours=\(hours)")) }
    func alerts() async throws -> [HomeAlert] { try await Answers.decode(AlertList.self, ask("alerts")).alerts }
    func markSeen(upTo id: Int) async throws { _ = try await ask("alerts/seen", ["up_to": id]) }
    func devices() async throws -> [PairedApp] { try await Answers.decode(PairedApps.self, ask("devices")).devices }
    func removeDevice(_ id: String) async throws { _ = try await ask("devices/remove", ["id": id]) }
    func logout() async throws { _ = try await ask("logout", [String: String]()) }

    private func ask(_ path: String) async throws -> Data { try await send(URLRequest(url: address.url(path))) }
    private func ask(_ path: String, _ body: some Encodable) async throws -> Data {
        var r = URLRequest(url: address.url(path))
        r.httpMethod = "POST"
        r.setValue("application/json", forHTTPHeaderField: "Content-Type")
        r.httpBody = try JSONEncoder().encode(body)
        return try await send(r)
    }

    private func send(_ request: URLRequest) async throws -> Data {
        guard !address.isFullName else { throw Problem.fullName }
        var request = request
        if let token { request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization") }
        do {
            let (data, response) = try await pin.run(session.dataTask(with: request))
            guard let http = response as? HTTPURLResponse else { throw Problem.badAnswer }
            guard http.statusCode == 200 else { throw Self.refusal(http.statusCode, data) }
            return data
        } catch let e as URLError {
            throw await problem(e)
        }
    }

    private static func refusal(_ status: Int, _ data: Data) -> Problem {
        guard let r = try? Answers.decode(Refusal.self, data).error else { return status == 401 ? .tokenRefused : .badAnswer }
        switch r.code {
        case "unauthorized": return .tokenRefused
        case "wrong_code": return .wrongCode
        case "code_expired": return .codeExpired
        case "too_many_tries": return .tooManyTries
        case "not_home_network": return .notHomeNetwork
        default: return .serverTrouble(r.message.map { String($0.prefix(200)) })
        }
    }

    private func problem(_ e: URLError) async -> any Error {
        if Task.isCancelled { return CancellationError() }
        switch e.code {
        case .cancelled where pin.refused.withLock({ $0 }) != nil: return Problem.otherCertificate
        case .notConnectedToInternet: return await localNetworkIsRefused() ? Problem.localNetworkRefused : Problem.notReached
        case .badServerResponse, .cannotParseResponse, .cannotDecodeRawData, .cannotDecodeContentData, .secureConnectionFailed: return Problem.badAnswer
        default: return Problem.notReached
        }
    }

    /// URLSession says "no internet" when macOS keeps an app off the local network; only Network tells the two apart.
    private func localNetworkIsRefused() async -> Bool {
        let connection = NWConnection(host: .init(address.host), port: .init(rawValue: UInt16(address.port))!, using: .tcp)
        let queue = DispatchQueue(label: "org.novrin.home.local-network")
        defer { connection.cancel() }
        let states = AsyncStream<NWConnection.State> { s in
            connection.stateUpdateHandler = { s.yield($0) }
            queue.asyncAfter(deadline: .now() + 2) { s.finish() }
        }
        connection.start(queue: queue)
        for await state in states {
            switch state {
            case .waiting: return connection.currentPath?.unsatisfiedReason == .localNetworkDenied
            case .ready, .failed, .cancelled: return false
            default: continue
            }
        }
        return false
    }
}
