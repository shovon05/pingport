import XCTest
@testable import PingPortProtocol

final class StateMergerTests: XCTestCase {
    func testHigherVersionWins() {
        let current = SyncState(isDndOn: true, stateVersion: 5)
        let incoming = SyncState(isDndOn: false, stateVersion: 6)
        let result = StateMerger.merge(current: current, incoming: incoming)
        XCTAssertEqual(result.state, SyncState(isDndOn: false, stateVersion: 6))
        XCTAssertTrue(result.didChangeLocalState)
    }

    func testLowerVersionIgnored() {
        let current = SyncState(isDndOn: false, stateVersion: 6)
        let incoming = SyncState(isDndOn: true, stateVersion: 5)
        let result = StateMerger.merge(current: current, incoming: incoming)
        XCTAssertEqual(result.state, current)
        XCTAssertFalse(result.didChangeLocalState)
    }

    func testTieResolvesToDndOn() {
        let currentOff = SyncState(isDndOn: false, stateVersion: 10)
        let incomingOn = SyncState(isDndOn: true, stateVersion: 10)
        let firstResult = StateMerger.merge(current: currentOff, incoming: incomingOn)
        XCTAssertEqual(firstResult.state, SyncState(isDndOn: true, stateVersion: 10))
        XCTAssertTrue(firstResult.didChangeLocalState)

        let currentOn = SyncState(isDndOn: true, stateVersion: 10)
        let incomingOff = SyncState(isDndOn: false, stateVersion: 10)
        let secondResult = StateMerger.merge(current: currentOn, incoming: incomingOff)
        XCTAssertEqual(secondResult.state, SyncState(isDndOn: true, stateVersion: 10))
        XCTAssertFalse(secondResult.didChangeLocalState)
    }

    func testEchoFilterIgnoresMatchingDuringRunAndSettleWindow() {
        let echoFilter = EchoFilter(settleSeconds: 5)
        echoFilter.beginApplying(targetIsDndOn: true)
        XCTAssertTrue(echoFilter.shouldIgnoreReport(reportedIsDndOn: true, nowUptime: 100))

        // After Shortcut exits, matching report inside 5 s settle window is still ignored.
        echoFilter.endApplying(nowUptime: 100)
        XCTAssertTrue(echoFilter.shouldIgnoreReport(reportedIsDndOn: true, nowUptime: 104.9))

        // After settle window expires, report is accepted as a real user action.
        XCTAssertFalse(echoFilter.shouldIgnoreReport(reportedIsDndOn: true, nowUptime: 105.1))
    }

    func testEchoFilterAcceptsOppositeReportImmediately() {
        let echoFilter = EchoFilter(settleSeconds: 5)
        echoFilter.beginApplying(targetIsDndOn: true)
        echoFilter.endApplying(nowUptime: 200)
        XCTAssertFalse(echoFilter.shouldIgnoreReport(reportedIsDndOn: false, nowUptime: 201))
        XCTAssertFalse(echoFilter.shouldIgnoreReport(reportedIsDndOn: true, nowUptime: 202))
    }
}
