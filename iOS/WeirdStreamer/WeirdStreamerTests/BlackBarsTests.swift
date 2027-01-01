import Testing
import UIKit
@testable import WeirdStreamer

struct BlackBarsTests {
    private func frame(_ picture: CGRect) -> CGImage {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        return UIGraphicsImageRenderer(size: CGSize(width: 320, height: 180), format: format).image { c in
            UIColor.black.setFill(); c.fill(CGRect(x: 0, y: 0, width: 320, height: 180))
            UIColor.gray.setFill(); c.fill(picture)
        }.cgImage!
    }

    @Test func barsAreMeasured() {
        #expect(BlackBars.of(frame(CGRect(x: 0, y: 23, width: 320, height: 134))) == BlackBars(x: 0, y: 23.0 / 180))
        #expect(BlackBars.of(frame(CGRect(x: 40, y: 0, width: 240, height: 180))) == BlackBars(x: 40.0 / 320, y: 0))
        #expect(BlackBars.of(frame(CGRect(x: 0, y: 0, width: 320, height: 180))) == BlackBars())
    }

    @Test func pictureFillsAWideScreen() {
        let bars = BlackBars(x: 0, y: 0.128)
        let wide = bars.fit(CGSize(width: 2520, height: 1080), aspect: 16 / 9)
        #expect(abs(wide - 1.3125) < 0.001) // the sides' edges
        #expect(bars.fit(CGSize(width: 1920, height: 1080), aspect: 16 / 9) == 1)
        #expect(BlackBars().fit(CGSize(width: 2520, height: 1080), aspect: 16 / 9) == 1)
    }
}
