import SwiftUI

/// Keeps the scroll of the ScrollView whose content it's in under `key` (AppModel.keptScroll) while something
/// opened from it covers it, and takes it up again as it's drawn: a page gone back to never shows its top first.
/// Forgotten keys (a page gone into, a Jump) start at the top.
struct KeepScroll: UIViewRepresentable {
    @Environment(AppModel.self) private var model
    let key: String

    func makeUIView(context: Context) -> KeeperView {
        let view = KeeperView()
        view.isUserInteractionEnabled = false
        return view
    }

    func updateUIView(_ view: KeeperView, context: Context) { view.keep(key, in: model) }

    final class KeeperView: UIView {
        private var key = ""
        private weak var model: AppModel?
        private weak var scroll: UIScrollView?
        private var watching: NSKeyValueObservation?
        private var target: CGFloat?
        private var tries = 0

        func keep(_ key: String, in model: AppModel) {
            self.model = model
            guard key != self.key else { return }
            self.key = key
            begin()
        }

        override func didMoveToWindow() {
            super.didMoveToWindow()
            if window == nil { watching = nil; scroll?.alpha = 1 } else { begin() }
        }

        private func begin() {
            guard window != nil, !key.isEmpty else { return }
            var parent = superview
            while let p = parent, !(p is UIScrollView) { parent = p.superview }
            guard let found = parent as? UIScrollView else { return }
            scroll = found
            watching = nil
            if let y = model?.keptScroll[key], y > 0 {
                target = y
                tries = 0
                found.alpha = 0 // until it's where it was
                restore()
            } else {
                target = nil
                watch()
            }
        }

        // A lazy list knows its height only as it's laid out: a few goes, a frame apart.
        private func restore() {
            guard let scroll, let target else { return }
            if scroll.isTracking || tries > 24 { done(); return }
            tries += 1
            scroll.layoutIfNeeded()
            let most = max(0, scroll.contentSize.height + scroll.adjustedContentInset.bottom - scroll.bounds.height)
            if most > 0 { scroll.setContentOffset(CGPoint(x: scroll.contentOffset.x, y: min(target, most)), animated: false) }
            if tries > 2, abs(scroll.contentOffset.y - target) < 1 { done(); return }
            Task { @MainActor [weak self] in
                try? await Task.sleep(for: .milliseconds(16))
                self?.restore()
            }
        }

        private func done() {
            target = nil
            scroll?.alpha = 1
            watch()
        }

        private func watch() {
            watching = scroll?.observe(\.contentOffset, options: [.new]) { [weak self] scroll, _ in
                MainActor.assumeIsolated {
                    guard let self, self.window != nil else { return }
                    self.model?.keptScroll[self.key] = scroll.contentOffset.y
                }
            }
        }
    }
}

extension View {
    /// Keeps the scroll of the ScrollView this is the content of (KeepScroll).
    func keepsScroll(_ key: String) -> some View { background(KeepScroll(key: key)) }
}
