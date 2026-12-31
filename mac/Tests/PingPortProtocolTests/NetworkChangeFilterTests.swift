import XCTest
@testable import PingPortProtocol

final class NetworkChangeFilterTests: XCTestCase {
    func testOnlyRelevantUpdatesTriggerSync() {
        var filter = NetworkChangeFilter()
        XCTAssertNil(filter.syncReason(signature: "en0|gw1"))
        XCTAssertNil(filter.syncReason(signature: "en0|gw1"))
        XCTAssertEqual(filter.syncReason(signature: "en0|gw2"), "network-change")
        XCTAssertNil(filter.syncReason(signature: nil))
        XCTAssertEqual(filter.syncReason(signature: "en0|gw2"), "network-restored")
        XCTAssertNil(filter.syncReason(signature: "en0|gw2"))
    }

    func testStartingOfflineSyncsWhenNetworkAppears() {
        var filter = NetworkChangeFilter()
        XCTAssertNil(filter.syncReason(signature: nil))
        XCTAssertEqual(filter.syncReason(signature: "en0|gw1"), "network-restored")
    }
}
