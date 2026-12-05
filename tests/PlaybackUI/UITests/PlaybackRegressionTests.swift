import XCTest
@MainActor final class PlaybackRegressionTests: XCTestCase {
    let app = XCUIApplication(bundleIdentifier: "io.github.gloriaguuuu.simo")
    override func setUp() { continueAfterFailure = false }
    func record(_ name: String) {
        let tree = XCTAttachment(string: app.debugDescription); tree.name = name + " AX"; tree.lifetime = .keepAlways; add(tree)
        let shot = XCTAttachment(screenshot: app.screenshot()); shot.name = name; shot.lifetime = .keepAlways; add(shot)
    }
    func launch(seed: Bool = false, mini: Bool = false) {
        app.launchArguments = ["-AppleLanguages", "(zh-Hans)", "-AppleLocale", "zh_CN", "-appInterfaceLanguage", "zh-Hans", "-openTrackNamed", "プロローグ.wav"]
        if seed { app.launchArguments += ["-seedLibrary"] }
        if mini { app.launchArguments += ["-miniOnly"] }
        app.launch()
        XCTAssertTrue(app.buttons[mini ? "workOptions" : "playerPlayPause"].waitForExistence(timeout: 50))
    }
    func test01BaselineResume() {
        launch(seed: true)
        record("baseline first playback")
        sleep(8)
        app.buttons["playerPlayPause"].tap()
        record("baseline paused before relaunch")
        app.terminate()
        launch()
        app.buttons["playerPlayPause"].tap()
        record("restored playback with compact subtitle")
        XCTAssertTrue(app.buttons["compactSubtitle"].exists)
        XCTAssertFalse(app.buttons["compactSubtitle"].label.contains("添加字幕"))
        XCTAssertFalse(app.buttons["compactSubtitle"].label.isEmpty)
        app.buttons["expandSubtitles"].tap()
        XCTAssertTrue(app.buttons["collapseSubtitles"].waitForExistence(timeout: 6))
        record("baseline full subtitles")
        app.buttons["collapseSubtitles"].tap()
        record("baseline after opening subtitles")
    }
    func test02MenuDuringPlayback() {
        launch(mini: true)
        for i in 0..<5 {
            app.buttons["workOptions"].tap()
            let edit = app.buttons["编辑作品资料…"]
            if !edit.waitForExistence(timeout: 3) { record("menu failed \(i)") }
            XCTAssertTrue(edit.exists, "Menu did not respond on attempt \(i)")
            edit.tap()
            XCTAssertTrue(app.buttons["saveMetadata"].waitForExistence(timeout: 5))
            app.buttons["取消"].firstMatch.tap()
            XCTAssertTrue(app.buttons["workOptions"].waitForExistence(timeout: 5))
        }
        record("five work menus during playback")
    }
    func test03ClipAdjustAuditionAndCollection() {
        launch()
        app.buttons["markClipStart"].tap()
        sleep(1)
        app.buttons["playerPlayPause"].tap()
        app.buttons["saveClip"].tap()
        XCTAssertTrue(app.buttons["subtitleClipGroup"].waitForExistence(timeout: 5))
        setTime("End", seconds: 45)
        setTime("Start", seconds: 44)
        let startLabel = app.buttons["subtitleClipStartTime"].label
        app.buttons["subtitleClipNudge-start--100"].tap()
        XCTAssertNotEqual(app.buttons["subtitleClipStartTime"].label, startLabel)
        app.buttons["subtitleClipNudge-start-100"].tap()
        XCTAssertEqual(app.buttons["subtitleClipStartTime"].label, startLabel)
        let endLabel = app.buttons["subtitleClipEndTime"].label
        app.buttons["subtitleClipNudge-end--500"].tap()
        XCTAssertNotEqual(app.buttons["subtitleClipEndTime"].label, endLabel)
        app.buttons["subtitleClipNudge-end-500"].tap()
        XCTAssertEqual(app.buttons["subtitleClipEndTime"].label, endLabel)
        let audition = app.buttons["subtitleClipAudition"]
        audition.tap()
        let position = app.staticTexts["subtitleClipAuditionPosition"]
        XCTAssertTrue(position.waitForExistence(timeout: 5))
        let endReached = NSPredicate(format: "label == %@", "00:45.000")
        XCTAssertEqual(XCTWaiter.wait(for: [XCTNSPredicateExpectation(predicate: endReached, object: position)], timeout: 8), .completed)
        XCTAssertEqual(audition.value as? String, "已暂停")
        XCTAssertEqual(app.buttons["subtitleClipEndTime"].label, endLabel)
        record("audition stopped at selected track tail")
        // Replaying a short tail must remain on the original queue item.
        audition.tap()
        XCTAssertEqual(XCTWaiter.wait(for: [XCTNSPredicateExpectation(predicate: endReached, object: position)], timeout: 8), .completed)
        XCTAssertEqual(audition.value as? String, "已暂停")
        let group = app.buttons["subtitleClipGroup"]
        scrollTo(group); group.tap()
        record("collection selection while confirming clip")
        let choice = app.buttons["试听回归合集"].firstMatch
        XCTAssertTrue(choice.waitForExistence(timeout: 5)); choice.tap()
        if !group.waitForExistence(timeout: 2) { app.navigationBars.buttons.firstMatch.tap() }
        XCTAssertTrue(group.waitForExistence(timeout: 5))
        XCTAssertTrue(group.label.contains("试听回归合集") || (group.value as? String)?.contains("试听回归合集") == true)
        let save = app.buttons["saveSubtitleClip"]
        scrollTo(save); XCTAssertTrue(save.isEnabled); save.tap()
        XCTAssertTrue(app.buttons["playerPlayPause"].waitForExistence(timeout: 10))
        record("saved one second clip")
    }
    func scrollTo(_ element: XCUIElement) {
        for _ in 0..<6 {
            if element.exists && element.isHittable { return }
            app.swipeUp()
        }
        XCTAssertTrue(element.exists && element.isHittable)
    }
    func setTime(_ endpoint: String, seconds: Int) {
        let button = app.buttons["subtitleClip\(endpoint)Time"]
        scrollTo(button); button.tap()
        XCTAssertTrue(app.buttons["applyClipTime"].waitForExistence(timeout: 5))
        let wheels = app.pickerWheels
        XCTAssertEqual(wheels.count, 3)
        wheels.element(boundBy: 0).adjust(toPickerWheelValue: "00")
        wheels.element(boundBy: 1).adjust(toPickerWheelValue: String(format: "%02d", seconds))
        wheels.element(boundBy: 2).adjust(toPickerWheelValue: "000")
        XCTAssertTrue(app.buttons["applyClipTime"].isEnabled)
        app.buttons["applyClipTime"].tap()
        XCTAssertTrue(button.waitForExistence(timeout: 5))
    }
}
