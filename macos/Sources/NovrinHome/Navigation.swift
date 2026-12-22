import Foundation
import HomeCore

/// Where people are in the window, and what is being asked of them.
@MainActor @Observable final class Navigation {
    enum Question: Equatable {
        /// A link was opened: nothing is asked of that address before people say yes.
        case pair(PairLink)
        case badLink
        case pairAnother(address: String)
        /// With its name: the server leaves the list before the question closes.
        case forget(UUID, name: String)
        case remove(PairedApp, UUID)
    }

    var section = "home"
    /// The server that is shown, when there are several.
    var chosen: UUID?
    var message: String?
    /// The window itself, not the panel in the menu bar.
    var windowIsSeen = false
    private(set) var question: Question?
    private(set) var isBusy = false
    /// Why the question could not be done.
    private(set) var problem: String?
    let model: HomeModel

    init(_ model: HomeModel) {
        self.model = model
        #if DEBUG
        section = ProcessInfo.processInfo.environment["NOVRIN_SECTION"] ?? section
        #endif
    }

    var server: ServerModel? { model.servers.first { $0.id == chosen } ?? model.servers.first }

    func ask(_ new: Question) {
        guard !isBusy else { return }
        (question, problem) = (new, nil)
    }
    func close() { if !isBusy { (question, problem) = (nil, nil) } }

    /// A link never takes the place of a question with a yes: people would answer another one than they read.
    func open(_ url: URL) {
        let isAsking = switch question { case .pair, .forget, .remove: true; case .badLink, .pairAnother, nil: false }
        guard !isAsking, !isBusy else { return message = "A pairing link was opened meanwhile. Open it again when this is done." }
        ask(PairLink(url.absoluteString).map(Question.pair) ?? .badLink)
    }
    func open(server: UUID?) { (chosen, section) = (server ?? chosen, "alerts") }

    // MARK: Doing it

    func pair(_ link: PairLink) async { await pair { try await self.model.pair(link) } }
    func pair(address: String, code: String) async { await pair { try await self.model.pair(address: address, code: code) } }
    private func pair(_ work: () async throws -> ServerModel) async {
        await doing {
            chosen = try await work().id
            section = "home"
        }
    }

    func forget(_ server: ServerModel) async {
        await doing {
            let name = server.name
            if await !model.forget(server) {
                message = "\(name) is forgotten on this Mac, but it could not be told. On the server, remove this Mac from the paired apps."
            }
        }
    }
    func remove(_ app: PairedApp, from server: ServerModel) async { await doing { try await server.removeDevice(app) } }

    private func doing(_ work: () async throws -> Void) async {
        guard !isBusy else { return }
        (isBusy, problem) = (true, nil)
        do {
            try await work()
            question = nil
        } catch { problem = error.localizedDescription }
        isBusy = false
    }
}
