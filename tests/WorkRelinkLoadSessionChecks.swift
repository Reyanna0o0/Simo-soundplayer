import Foundation

@main
struct WorkRelinkLoadSessionChecks {
    static func main() {
        var passed = 0
        var state = WorkRelinkLoadSession()
        let first = UUID(), second = UUID()
        var selections: [Int: String] = [:]
        func preselect() { selections = [1: "2SEなし/01.wav", 2: "2SEなし/02.wav"] }

        precondition(state.begin(first) && state.isLoading && state.accepts(first))
        precondition(!state.begin(first))
        preselect()
        state.finish(first, succeeded: true)
        precondition(!state.isLoading)
        passed += 1

        // Root reappearance must not preselect over a returned manual choice.
        selections[1] = "1通常版/01.wav"
        if state.begin(first) { preselect() }
        precondition(selections[1] == "1通常版/01.wav" && !state.isLoading)
        passed += 1

        selections[2] = "1通常版/02.wav"
        if state.begin(first) { preselect() }
        precondition(selections == [1: "1通常版/01.wav", 2: "1通常版/02.wav"])
        passed += 1

        // Picking even the same folder again gets a fresh revision and defaults.
        precondition(state.begin(second)); preselect()
        state.finish(second, succeeded: true)
        precondition(selections[1] == "2SEなし/01.wav" && !state.begin(second))
        passed += 1

        let failed = UUID()
        precondition(state.begin(failed))
        state.finish(failed, succeeded: false)
        precondition(!state.isLoading && state.begin(failed))
        state.finish(failed, succeeded: false)
        passed += 1 // Error/cancellation clears loading and allows retry.

        let old = UUID(), newest = UUID()
        precondition(state.begin(old) && state.begin(newest))
        precondition(!state.accepts(old) && state.accepts(newest))
        state.finish(old, succeeded: true)
        precondition(state.isLoading && state.loadedRevision == second)
        state.finish(old, succeeded: false)
        precondition(state.isLoading && state.accepts(newest))
        passed += 1 // A late old success or cancellation cannot finish the latest request.

        state.finish(newest, succeeded: true)
        precondition(!state.isLoading && state.loadedRevision == newest)
        precondition(!state.begin(newest))
        passed += 1

        print("Work relink load session checks: \(passed) passed, 0 failed")
    }
}
