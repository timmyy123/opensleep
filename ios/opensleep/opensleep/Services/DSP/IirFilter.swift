import Foundation

class IirFilterCoefficients {
    var a: [Double] = []
    var b: [Double] = []
}

class IirFilter {
    private let a: [Double]
    private let b: [Double]
    private var buf1: [Double]
    private var buf2: [Double]
    private let n1: Int
    private let n2: Int

    init(coefficients: IirFilterCoefficients) {
        self.a = coefficients.a
        self.b = coefficients.b
        if a.isEmpty || b.isEmpty || a[0] != 1.0 {
            fatalError("Invalid coefficients.")
        }
        self.n1 = b.count - 1
        self.n2 = a.count - 1
        self.buf1 = [Double](repeating: 0.0, count: b.count)
        self.buf2 = [Double](repeating: 0.0, count: a.count)
    }

    func process(_ input: [Float], into output: inout [Float]) -> Double {
        let count = input.count
        let n1 = self.n1
        let n2 = self.n2
        var signalSum = 0.0
        a.withUnsafeBufferPointer { aBuffer in
            b.withUnsafeBufferPointer { bBuffer in
                buf1.withUnsafeMutableBufferPointer { xBuffer in
                    buf2.withUnsafeMutableBufferPointer { yBuffer in
                        input.withUnsafeBufferPointer { inBuffer in
                            output.withUnsafeMutableBufferPointer { outBuffer in
                                let aP = aBuffer.baseAddress!
                                let bP = bBuffer.baseAddress!
                                let x = xBuffer.baseAddress!
                                let y = yBuffer.baseAddress!
                                let inP = inBuffer.baseAddress!
                                let outP = outBuffer.baseAddress!
                                var k = 0
                                while k < count {
                                    if n1 > 0 {
                                        memmove(x + 1, x, n1 * MemoryLayout<Double>.stride)
                                    }
                                    x[0] = Double(inP[k])
                                    var d2 = bP[0] * x[0]
                                    var i = 1
                                    while i <= n1 {
                                        d2 += bP[i] * x[i]
                                        i += 1
                                    }
                                    i = 1
                                    while i <= n2 {
                                        d2 -= aP[i] * y[i]
                                        i += 1
                                    }
                                    if n2 > 0 {
                                        if n2 > 1 {
                                            memmove(y + 2, y + 1, (n2 - 1) * MemoryLayout<Double>.stride)
                                        }
                                        y[1] = d2
                                    }
                                    let value = Float(d2)
                                    outP[k] = value
                                    signalSum += Double(abs(value))
                                    k += 1
                                }
                            }
                        }
                    }
                }
            }
        }
        return signalSum
    }
}
