import AppKit
import CoreImage
import Foundation
import PingPortProtocol

enum TerminalQrCode {
    static func render(text: String) -> String? {
        guard let filter = CIFilter(name: "CIQRCodeGenerator"),
              let inputData = text.data(using: .utf8) else {
            return nil
        }
        filter.setValue(inputData, forKey: "inputMessage")
        filter.setValue("M", forKey: "inputCorrectionLevel")
        guard let outputImage = filter.outputImage else {
            return nil
        }

        let extent = outputImage.extent.integral
        let width = Int(extent.width)
        let height = Int(extent.height)
        guard width > 0, height > 0 else {
            return nil
        }

        let context = CIContext(options: nil)
        var bitmap = [UInt8](repeating: 0, count: width * height)
        context.render(
            outputImage,
            toBitmap: &bitmap,
            rowBytes: width,
            bounds: extent,
            format: .L8,
            colorSpace: nil
        )

        let quietZone = 2
        let totalWidth = width + quietZone * 2
        let totalHeight = height + quietZone * 2

        func isDark(x: Int, y: Int) -> Bool {
            let shiftedX = x - quietZone
            let shiftedY = y - quietZone
            if shiftedX < 0 || shiftedY < 0 || shiftedX >= width || shiftedY >= height {
                return false
            }
            let row = (height - 1) - shiftedY
            return bitmap[row * width + shiftedX] < 128
        }

        var lines: [String] = []
        var y = 0
        while y < totalHeight {
            var line = ""
            line.reserveCapacity(totalWidth)
            for x in 0..<totalWidth {
                let topDark = isDark(x: x, y: y)
                let bottomDark = (y + 1 < totalHeight) ? isDark(x: x, y: y + 1) : false
                switch (topDark, bottomDark) {
                case (true, true): line.append("█")
                case (true, false): line.append("▀")
                case (false, true): line.append("▄")
                case (false, false): line.append(" ")
                }
            }
            lines.append(line)
            y += 2
        }
        return lines.joined(separator: "\n")
    }

    /// Generates a crisp, quiet-zone-padded NSImage QR code for the native SwiftUI window.
    static func renderImage(text: String, scale: CGFloat = 10) -> NSImage? {
        guard let filter = CIFilter(name: "CIQRCodeGenerator"),
              let inputData = text.data(using: .utf8) else {
            return nil
        }
        filter.setValue(inputData, forKey: "inputMessage")
        filter.setValue("M", forKey: "inputCorrectionLevel")
        guard let outputImage = filter.outputImage else {
            return nil
        }
        let scaled = outputImage.transformed(by: CGAffineTransform(scaleX: scale, y: scale))
        let rep = NSCIImageRep(ciImage: scaled)
        let image = NSImage(size: rep.size)
        image.addRepresentation(rep)
        return image
    }
}
