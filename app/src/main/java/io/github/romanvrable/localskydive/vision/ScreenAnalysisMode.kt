package io.github.romanvrable.localskydive.vision

internal enum class ScreenAnalysisMode(val label: String, val instruction: String) {
    ASK(
        "Ask",
        "Answer the user's question about this screenshot. Use an answer action; do not propose a tap.",
    ),
    GUIDE(
        "Guide",
        "Explain the next step for the user to carry out manually. Use an answer action.",
    ),
    REVIEW(
        "Review proposal",
        "Propose only one next action for the user to review. It will not be executed.",
    ),
}
