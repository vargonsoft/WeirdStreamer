import UIKit

/// Black bars that are part of a video's picture: each side's share of its width (`x`) and height (`y`).
/// Android's `BlackBars` (PictureRotation.kt) is the same.
struct BlackBars: Equatable {
    var x: CGFloat = 0
    var y: CGFloat = 0
    var any: Bool { x > 0 || y > 0 }

    /// How much a picture shown fitted in `box` grows for what's inside its bars to fit there.
    func fit(_ box: CGSize, aspect: CGFloat) -> CGFloat {
        guard any, aspect > 0, box.width > 0, box.height > 0 else { return 1 }
        let width = min(box.width, box.height * aspect)
        return min(box.width / (width * (1 - 2 * x)), box.height / (width / aspect * (1 - 2 * y)))
    }

    /// The bars in a video, from its preview frames: the narrowest any of 16 across it has, so a dark scene or one
    /// that fills the picture doesn't count as bars.
    static func find(_ frames: [TrickplayFrame], client: ServerClient?) async -> BlackBars {
        var found = BlackBars(x: 0.5, y: 0.5), read = 0
        for i in 0..<16 where !frames.isEmpty {
            let frame = frames[min(frames.count - 1, Int(Double(frames.count) * (0.1 + 0.8 * Double(i) / 15)))]
            guard !Task.isCancelled, let image = await load(frame.url, client),
                  let bars = await Task.detached(operation: { of(image) }).value else { continue }
            found.x = min(found.x, bars.x)
            found.y = min(found.y, bars.y)
            read += 1
            if found.x < least && found.y < least { break }
        }
        let real = { (share: CGFloat) in read >= 4 && share >= least && share <= 0.3 ? share : 0 }
        return BlackBars(x: real(found.x), y: real(found.y))
    }

    private static let least: CGFloat = 0.03 // a thinner bar isn't worth it

    private static func load(_ address: String, _ client: ServerClient?) async -> CGImage? {
        if address.hasPrefix("file:"), let file = URL(string: address) { // saved with a download
            return (try? Data(contentsOf: file)).flatMap(UIImage.init(data:))?.cgImage
        }
        guard let client, let url = client.url(for: address) else { return nil }
        return (try? await client.image(at: url)).flatMap(UIImage.init(data:))?.cgImage
    }

    nonisolated static func of(_ image: CGImage) -> BlackBars? {
        let w = image.width, h = image.height
        var pixels = [UInt8](repeating: 0, count: w * h)
        let drawn = pixels.withUnsafeMutableBytes { bytes -> Bool in
            guard let gray = CGContext(data: bytes.baseAddress, width: w, height: h, bitsPerComponent: 8, bytesPerRow: w,
                                       space: CGColorSpaceCreateDeviceGray(), bitmapInfo: CGImageAlphaInfo.none.rawValue) else { return false }
            gray.draw(image, in: CGRect(x: 0, y: 0, width: w, height: h))
            return true
        }
        guard drawn else { return nil }
        // A few lit pixels are the picture compression's
        let darkRow = { (r: Int) in (0..<w).reduce(0) { $0 + (pixels[r * w + $1] > 28 ? 1 : 0) } <= w / 50 }
        let darkColumn = { (c: Int) in (0..<h).reduce(0) { $0 + (pixels[$1 * w + c] > 28 ? 1 : 0) } <= h / 50 }
        let rows = (0..<h / 2).first { !darkRow($0) || !darkRow(h - 1 - $0) } ?? h / 2
        let columns = (0..<w / 2).first { !darkColumn($0) || !darkColumn(w - 1 - $0) } ?? w / 2
        return BlackBars(x: CGFloat(columns) / CGFloat(w), y: CGFloat(rows) / CGFloat(h))
    }
}
