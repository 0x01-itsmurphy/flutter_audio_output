import AVFoundation
import Flutter
import UIKit
import XCTest
import flutter_audio_output

/// Review tests for PR #9 (iOS): the plugin must not touch the shared
/// AVAudioSession until a route change is requested.
class RunnerTests: XCTestCase {

  private let session = AVAudioSession.sharedInstance()

  override func setUpWithError() throws {
    // Simulate an app that configured its own media session.
    try session.setCategory(.ambient, mode: .default, options: [])
  }

  private func call(_ plugin: SwiftFlutterAudioOutputPlugin, _ method: String) -> Any? {
    var value: Any?
    let done = expectation(description: method)
    plugin.handle(FlutterMethodCall(methodName: method, arguments: nil)) { result in
      value = result
      done.fulfill()
    }
    wait(for: [done], timeout: 2)
    return value
  }

  func testInitDoesNotChangeAppAudioSession() {
    _ = SwiftFlutterAudioOutputPlugin()
    XCTAssertEqual(session.category, .ambient)
  }

  func testReadOnlyQueriesDoNotChangeAppAudioSession() {
    let plugin = SwiftFlutterAudioOutputPlugin()

    let current = call(plugin, "getCurrentOutput") as? [String]
    XCTAssertEqual(current?.count, 2)
    XCTAssertNotNil(current.flatMap { Int($0[1]) })

    XCTAssertNotNil(call(plugin, "getAvailableInputs") as? [[String]])
    XCTAssertTrue((call(plugin, "getPlatformVersion") as? String)?.hasPrefix("iOS ") ?? false)

    XCTAssertEqual(session.category, .ambient)
  }

  func testReleaseReturnsNilAndDoesNotChangeSession() {
    let plugin = SwiftFlutterAudioOutputPlugin()
    let value = call(plugin, "release")
    XCTAssertTrue(value == nil || value is NSNull, "release should answer nil, got \(String(describing: value))")
    XCTAssertEqual(session.category, .ambient)
  }

  func testUnknownMethodIsNotImplemented() {
    let plugin = SwiftFlutterAudioOutputPlugin()
    XCTAssertTrue((call(plugin, "doesNotExist") as AnyObject) === FlutterMethodNotImplemented)
  }

  func testChangeToSpeakerConfiguresPlayAndRecord() {
    let plugin = SwiftFlutterAudioOutputPlugin()
    XCTAssertEqual(call(plugin, "changeToSpeaker") as? Bool, true)
    XCTAssertEqual(session.category, .playAndRecord)
    XCTAssertTrue(session.categoryOptions.contains(.defaultToSpeaker))
  }

  func testChangeToReceiverConfiguresVoiceChat() {
    let plugin = SwiftFlutterAudioOutputPlugin()
    XCTAssertEqual(call(plugin, "changeToReceiver") as? Bool, true)
    XCTAssertEqual(session.category, .playAndRecord)
    XCTAssertEqual(session.mode, .voiceChat)
  }

  /// Documents current PR behaviour: with no Bluetooth device, the request
  /// fails, but setupAudioSession() has already run (session reconfigured).
  func testChangeToBluetoothWithoutDeviceFails() {
    let plugin = SwiftFlutterAudioOutputPlugin()
    XCTAssertEqual(call(plugin, "changeToBluetooth") as? Bool, false)
    print("REVIEW: category after failed changeToBluetooth = \(session.category.rawValue)")
  }
}
