import UIKit
import WebKit
import Photos
import CryptoKit
import UniformTypeIdentifiers

/// غلاف آيفون وآيباد: يعرض الواجهة المشتركة (www) ويخدمها بمحرك المسح.
/// العقد مع الواجهة هو نفسه عقد أندرويد (انظر README).
@main
final class AppDelegate: UIResponder, UIApplicationDelegate {
    var window: UIWindow?
    func application(_ application: UIApplication,
                     didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        window = UIWindow(frame: UIScreen.main.bounds)
        window?.rootViewController = MainVC()
        window?.makeKeyAndVisible()
        return true
    }
}

final class MainVC: UIViewController, WKURLSchemeHandler, WKScriptMessageHandler, UIDocumentPickerDelegate {
    private var web: WKWebView!
    private var live = Set<ObjectIdentifier>()          // الطلبات التي لم تُلغَ
    private var result = Data("{\"groups\":[]}".utf8)
    private let work = DispatchQueue(label: "scan", qos: .userInitiated)
    private var cancel = false
    private var folder: URL?
    private let quarantine = "المكررات"

    override var preferredStatusBarStyle: UIStatusBarStyle { .lightContent }

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = UIColor(red: 0x17 / 255, green: 0x3a / 255, blue: 0x2b / 255, alpha: 1)
        let cfg = WKWebViewConfiguration()
        cfg.setURLSchemeHandler(self, forURLScheme: "app")
        cfg.userContentController.add(self, name: "bridge")
        web = WKWebView(frame: view.bounds, configuration: cfg)
        web.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        web.isOpaque = false
        web.backgroundColor = .clear
        web.scrollView.bounces = false
        web.scrollView.contentInsetAdjustmentBehavior = .never
        view.addSubview(web)
        web.load(URLRequest(url: URL(string: "app://local/index.html")!))
    }

    // MARK: الجسر

    private func emit(_ name: String, _ data: [String: Any] = [:]) {
        guard let d = try? JSONSerialization.data(withJSONObject: data), let s = String(data: d, encoding: .utf8) else { return }
        DispatchQueue.main.async { self.web.evaluateJavaScript("window.Bridge&&Bridge.emit('\(name)',\(s))", completionHandler: nil) }
    }

    private var granted: Bool {
        let s = PHPhotoLibrary.authorizationStatus(for: .readWrite)
        return s == .authorized || s == .limited
    }

    private func emitCaps() {
        emit("caps", ["platform": "ios", "types": ["image", "video", "folder"], "move": "album", "granted": granted, "sd": false])
    }

    func userContentController(_ c: WKUserContentController, didReceive m: WKScriptMessage) {
        guard let s = m.body as? String, let d = s.data(using: .utf8),
              let o = try? JSONSerialization.jsonObject(with: d) as? [String: Any], let cmd = o["cmd"] as? String else { return }
        switch cmd {
        case "ready": emitCaps()
        case "permission": askPermission()
        case "cancel": cancel = true
        case "scan":
            let types = o["types"] as? [String] ?? []
            cancel = false
            if types.contains("folder") { pickFolder() } else { work.async { self.scanPhotos(types) } }
        case "delete", "move":
            let ids = o["ids"] as? [String] ?? []
            work.async { self.apply(cmd, ids) }
        default: break
        }
    }

    private func askPermission() {
        if PHPhotoLibrary.authorizationStatus(for: .readWrite) == .notDetermined {
            PHPhotoLibrary.requestAuthorization(for: .readWrite) { _ in self.emitCaps() }
        } else if let u = URL(string: UIApplication.openSettingsURLString) {
            UIApplication.shared.open(u)
        }
    }

    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        NotificationCenter.default.addObserver(forName: UIApplication.didBecomeActiveNotification, object: nil, queue: .main) { [weak self] _ in self?.emitCaps() }
    }

    // MARK: المسح

    private struct Item { let id: String; let name: String; let dir: String; let date: Double; let size: Int64; let type: String }

    private func progress(_ phase: String, _ done: Int, _ total: Int) {
        emit("progress", ["phase": phase, "done": done, "total": total])
    }

    /// يجمع بالحجم، ثم يطابق ببصمة المحتوى كاملًا. `hash` تعيد nil إن تعذّرت القراءة.
    private func finish(_ items: [Item], hash: (Item) -> String?) {
        var bySize = [Int64: [Item]]()
        for i in items { bySize[i.size, default: []].append(i) }
        let cand = bySize.values.filter { $0.count > 1 }
        let total = cand.reduce(0) { $0 + $1.count }
        var done = 0
        var groups = [[Item]]()
        progress("hash", 0, total)
        for list in cand {
            var byHash = [String: [Item]]()
            for i in list {
                if cancel { return }
                if let h = hash(i) { byHash[h, default: []].append(i) }
                done += 1
                if done % 5 == 0 { progress("hash", done, total) }
            }
            for g in byHash.values where g.count > 1 { groups.append(g.sorted { $0.date < $1.date }) }
        }
        progress("hash", total, total)
        groups.sort { $0[0].size * Int64($0.count - 1) > $1[0].size * Int64($1.count - 1) }
        let json: [String: Any] = ["groups": groups.map { g in
            ["type": g[0].type, "size": g[0].size,
             "files": g.map { ["id": $0.id, "name": $0.name, "dir": $0.dir, "date": $0.date] }] as [String: Any]
        }]
        result = (try? JSONSerialization.data(withJSONObject: json)) ?? result
        if !cancel { emit("result") }
    }

    private func resource(_ a: PHAsset) -> PHAssetResource? {
        let rs = PHAssetResource.assetResources(for: a)
        return rs.first { $0.type == .photo || $0.type == .video } ?? rs.first
    }

    private func scanPhotos(_ types: [String]) {
        guard granted else { emitCaps(); return }
        var items = [Item]()
        var res = [String: PHAssetResource]()
        var kinds = [(PHAssetMediaType, String)]()
        if types.contains("image") { kinds.append((.image, "image")) }
        if types.contains("video") { kinds.append((.video, "video")) }
        for (mt, name) in kinds {
            let all = PHAsset.fetchAssets(with: mt, options: nil)
            for n in 0..<all.count {
                if cancel { return }
                let a = all.object(at: n)
                guard let r = resource(a), let size = (r.value(forKey: "fileSize") as? NSNumber)?.int64Value, size > 0 else { continue }
                res[a.localIdentifier] = r
                items.append(Item(id: a.localIdentifier, name: r.originalFilename, dir: "",
                                  date: (a.creationDate?.timeIntervalSince1970 ?? 0) * 1000, size: size, type: name))
                if items.count % 300 == 0 { progress("list", items.count, 0) }
            }
        }
        progress("list", items.count, 0)
        finish(items) { item in
            guard let r = res[item.id] else { return nil }
            var md5 = Insecure.MD5()
            var failed = false
            let sem = DispatchSemaphore(value: 0)
            let opt = PHAssetResourceRequestOptions()
            opt.isNetworkAccessAllowed = false          // ما في iCloud وحده لا يُنزَّل ولا يُحذف
            PHAssetResourceManager.default().requestData(for: r, options: opt, dataReceivedHandler: { md5.update(data: $0) },
                                                         completionHandler: { e in failed = e != nil; sem.signal() })
            sem.wait()
            return failed ? nil : md5.finalize().map { String(format: "%02x", $0) }.joined()
        }
    }

    private func pickFolder() {
        let p = UIDocumentPickerViewController(forOpeningContentTypes: [.folder])
        p.delegate = self
        present(p, animated: true)
    }

    func documentPickerWasCancelled(_ controller: UIDocumentPickerViewController) {
        emit("cancelled")
    }

    func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) {
        guard let u = urls.first else { return }
        folder?.stopAccessingSecurityScopedResource()
        _ = u.startAccessingSecurityScopedResource()
        folder = u
        work.async { self.scanFolder(u) }
    }

    private func scanFolder(_ root: URL) {
        var items = [Item]()
        let keys: [URLResourceKey] = [.isRegularFileKey, .fileSizeKey, .contentModificationDateKey]
        if let en = FileManager.default.enumerator(at: root, includingPropertiesForKeys: keys, options: [.skipsHiddenFiles]) {
            for case let f as URL in en {
                if cancel { return }
                if f.lastPathComponent == quarantine { en.skipDescendants(); continue }
                guard let v = try? f.resourceValues(forKeys: Set(keys)), v.isRegularFile == true, let size = v.fileSize, size > 0 else { continue }
                items.append(Item(id: "f:" + f.path, name: f.lastPathComponent, dir: f.deletingLastPathComponent().path + "/",
                                  date: (v.contentModificationDate?.timeIntervalSince1970 ?? 0) * 1000, size: Int64(size), type: "folder"))
                if items.count % 300 == 0 { progress("list", items.count, 0) }
            }
        }
        progress("list", items.count, 0)
        finish(items) { item in
            guard let h = try? FileHandle(forReadingFrom: URL(fileURLWithPath: String(item.id.dropFirst(2)))) else { return nil }
            defer { try? h.close() }
            var md5 = Insecure.MD5()
            while true {
                let d = h.readData(ofLength: 1 << 18)
                if d.isEmpty { break }
                md5.update(data: d)
            }
            return md5.finalize().map { String(format: "%02x", $0) }.joined()
        }
    }

    // MARK: الحذف والنقل

    private func apply(_ op: String, _ ids: [String]) {
        var failed = [String]()
        var dest: String?
        let files = ids.filter { $0.hasPrefix("f:") }
        let photos = ids.filter { !$0.hasPrefix("f:") }
        let fm = FileManager.default

        for (n, id) in files.enumerated() {
            let u = URL(fileURLWithPath: String(id.dropFirst(2)))
            guard let root = folder, u.path.hasPrefix(root.path + "/") else { failed.append(id); continue }
            do {
                if op == "delete" {
                    try fm.removeItem(at: u)
                } else {
                    let dir = root.appendingPathComponent(quarantine, isDirectory: true)
                    try fm.createDirectory(at: dir, withIntermediateDirectories: true)
                    var to = dir.appendingPathComponent(u.lastPathComponent)
                    var k = 2
                    while fm.fileExists(atPath: to.path) {
                        to = dir.appendingPathComponent(u.deletingPathExtension().lastPathComponent + " (\(k))" + (u.pathExtension.isEmpty ? "" : "." + u.pathExtension))
                        k += 1
                    }
                    try fm.moveItem(at: u, to: to)
                    dest = dir.path
                }
            } catch { failed.append(id) }
            if n % 40 == 0 { emit("opprogress", ["done": n, "total": ids.count]) }
        }

        if !photos.isEmpty {
            let assets = PHAsset.fetchAssets(withLocalIdentifiers: photos, options: nil)
            let sem = DispatchSemaphore(value: 0)
            var ok = false
            if op == "delete" {
                // النظام يعرض تأكيدًا واحدًا للكل، والمحذوف يذهب إلى «المحذوفة مؤخرًا»
                PHPhotoLibrary.shared().performChanges({ PHAssetChangeRequest.deleteAssets(assets) }) { s, _ in ok = s; sem.signal() }
            } else {
                let name = quarantine
                PHPhotoLibrary.shared().performChanges({
                    let o = PHFetchOptions()
                    o.predicate = NSPredicate(format: "title = %@", name)
                    let found = PHAssetCollection.fetchAssetCollections(with: .album, subtype: .albumRegular, options: o).firstObject
                    let req = found.flatMap { PHAssetCollectionChangeRequest(for: $0) }
                        ?? PHAssetCollectionChangeRequest.creationRequestForAssetCollection(withTitle: name)
                    req.addAssets(assets)
                }) { s, _ in ok = s; sem.signal() }
            }
            sem.wait()
            if !ok {
                if files.isEmpty { emit("done", ["op": op, "cancelled": true]); return }
                failed.append(contentsOf: photos)
            }
        }
        var d: [String: Any] = ["op": op, "failed": failed]
        if let dest = dest { d["dest"] = dest }
        emit("done", d)
    }

    // MARK: خدمة الواجهة والصور المصغّرة (app://local/…)

    private func respond(_ task: WKURLSchemeTask, _ data: Data?, _ mime: String) {
        DispatchQueue.main.async {
            guard self.live.remove(ObjectIdentifier(task)) != nil, let url = task.request.url else { return }
            let ok = data != nil
            let r = HTTPURLResponse(url: url, statusCode: ok ? 200 : 404, httpVersion: "HTTP/1.1",
                                    headerFields: ["Content-Type": mime, "Cache-Control": "no-store"])!
            task.didReceive(r)
            task.didReceive(data ?? Data())
            task.didFinish()
        }
    }

    func webView(_ webView: WKWebView, stop urlSchemeTask: WKURLSchemeTask) {
        live.remove(ObjectIdentifier(urlSchemeTask))
    }

    func webView(_ webView: WKWebView, start task: WKURLSchemeTask) {
        live.insert(ObjectIdentifier(task))
        guard let url = task.request.url else { respond(task, nil, "text/plain"); return }
        let path = url.path
        if path == "/api/result" { respond(task, result, "application/json"); return }
        if path == "/api/thumb" {
            let q = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems
            let id = q?.first { $0.name == "id" }?.value ?? ""
            let side = CGFloat(Int(q?.first { $0.name == "s" }?.value ?? "") ?? 220)
            guard let a = PHAsset.fetchAssets(withLocalIdentifiers: [id], options: nil).firstObject else { respond(task, nil, "image/jpeg"); return }
            let o = PHImageRequestOptions()
            o.deliveryMode = .highQualityFormat
            o.resizeMode = .fast
            o.isNetworkAccessAllowed = false
            PHImageManager.default().requestImage(for: a, targetSize: CGSize(width: side, height: side), contentMode: .aspectFill, options: o) { img, _ in
                self.respond(task, img?.jpegData(compressionQuality: 0.78), "image/jpeg")
            }
            return
        }
        guard !path.contains(".."), let www = Bundle.main.url(forResource: "www", withExtension: nil) else { respond(task, nil, "text/plain"); return }
        let f = www.appendingPathComponent(path)
        let mime: String
        switch f.pathExtension {
        case "html": mime = "text/html; charset=utf-8"
        case "css": mime = "text/css; charset=utf-8"
        case "js": mime = "application/javascript; charset=utf-8"
        case "woff2": mime = "font/woff2"
        default: mime = "application/octet-stream"
        }
        respond(task, try? Data(contentsOf: f), mime)
    }
}
