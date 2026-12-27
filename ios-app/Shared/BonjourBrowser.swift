import Foundation
import Network

/// Zero-config mDNS/Bonjour browser discovering `_continuum._tcp` Windows peers over LAN.
@MainActor
public final class BonjourBrowser: ObservableObject {
    @Published public private(set) var discoveredPCs: [DiscoveredPC] = []
    @Published public private(set) var isSearching: Bool = false

    private var browser: NWBrowser?
    private var resolvingConnections: [String: NWConnection] = [:]
    private let queue = DispatchQueue(label: "com.continuum.bonjour", qos: .userInitiated)

    public init() {}

    public func start() {
        stop()
        let descriptor = NWBrowser.Descriptor.bonjourWithTXTRecord(
            type: ContinuumProtocol.serviceType,
            domain: nil
        )
        let params = NWParameters.tcp
        params.includePeerToPeer = false

        let browser = NWBrowser(for: descriptor, using: params)
        self.browser = browser

        browser.stateUpdateHandler = { [weak self] state in
            Task { @MainActor in
                switch state {
                case .ready:
                    self?.isSearching = true
                case .failed, .cancelled:
                    self?.isSearching = false
                default:
                    break
                }
            }
        }

        browser.browseResultsChangedHandler = { [weak self] results, _ in
            Task { @MainActor in
                self?.handleResults(results)
            }
        }

        browser.start(queue: queue)
        isSearching = true
    }

    public func stop() {
        browser?.cancel()
        browser = nil
        for (_, conn) in resolvingConnections {
            conn.cancel()
        }
        resolvingConnections.removeAll()
        isSearching = false
    }

    private func handleResults(_ results: Set<NWBrowser.Result>) {
        var activeIDs = Set<String>()
        for result in results {
            guard case let .service(name, type, domain, _) = result.endpoint else { continue }
            let key = "\(name).\(type)\(domain)"
            activeIDs.insert(key)

            var txtName = name
            var txtId: String?
            var txtPort: Int?
            var txtVer = 1

            if case let .bonjour(txt) = result.metadata {
                if let n = txt["name"], !n.isEmpty { txtName = n }
                txtId = txt["id"]
                if let p = txt["port"], let parsed = Int(p) { txtPort = parsed }
                if let v = txt["ver"], let parsed = Int(v) { txtVer = parsed }
            }

            if resolvingConnections[key] == nil {
                resolveEndpoint(
                    key: key,
                    endpoint: result.endpoint,
                    displayName: txtName,
                    pcId: txtId,
                    fallbackPort: txtPort,
                    version: txtVer
                )
            }
        }

        discoveredPCs.removeAll { !activeIDs.contains($0.id) }
        for key in Array(resolvingConnections.keys) where !activeIDs.contains(key) {
            resolvingConnections[key]?.cancel()
            resolvingConnections.removeValue(forKey: key)
        }
    }

    private func resolveEndpoint(
        key: String,
        endpoint: NWEndpoint,
        displayName: String,
        pcId: String?,
        fallbackPort: Int?,
        version: Int
    ) {
        let conn = NWConnection(to: endpoint, using: .tcp)
        resolvingConnections[key] = conn

        conn.stateUpdateHandler = { [weak self] state in
            switch state {
            case .ready:
                if let remoteEndpoint = conn.currentPath?.remoteEndpoint,
                   case let .hostPort(host, port) = remoteEndpoint {
                    let hostString = Self.extractCleanHost(host)
                    let resolvedPort = fallbackPort ?? Int(port.rawValue)
                    let discovered = DiscoveredPC(
                        id: key,
                        name: displayName,
                        host: hostString,
                        port: resolvedPort,
                        pcId: pcId,
                        protocolVersion: version
                    )
                    Task { @MainActor in
                        guard let self else { return }
                        if let idx = self.discoveredPCs.firstIndex(where: { $0.id == key }) {
                            self.discoveredPCs[idx] = discovered
                        } else {
                            self.discoveredPCs.append(discovered)
                        }
                    }
                }
                conn.cancel()
            case .failed, .cancelled:
                Task { @MainActor in
                    self?.resolvingConnections.removeValue(forKey: key)
                }
            default:
                break
            }
        }

        conn.start(queue: queue)
    }

    nonisolated private static func extractCleanHost(_ host: NWEndpoint.Host) -> String {
        switch host {
        case .ipv4(let addr):
            let raw = "\(addr)"
            return raw.components(separatedBy: "%").first ?? raw
        case .ipv6(let addr):
            let raw = "\(addr)"
            return raw.components(separatedBy: "%").first ?? raw
        case .name(let name, _):
            return name
        @unknown default:
            return "\(host)"
        }
    }
}
