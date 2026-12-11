#if canImport(Testing)
import Testing
import HyperUtil

@Suite("HyperUtil Swift Export Tests")
struct HyperUtilExportTests {
    @Test("HyperUtil swift module imported cleanly")
    func testSwiftModuleLoads() throws {
        #expect(Bool(true), "HyperUtil swift module imported cleanly")
    }
}
#elseif canImport(XCTest)
import XCTest
import HyperUtil

final class HyperUtilExportTests: XCTestCase {
    func testSwiftModuleLoads() throws {
        XCTAssertTrue(true, "HyperUtil swift module imported cleanly")
    }
}
#endif
