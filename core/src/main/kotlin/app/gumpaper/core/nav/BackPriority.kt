package app.gumpaper.core.nav

/**
 * The Back priority list (NAV-11), as one pure decision so every state can be tested without a
 * device. Back is always consumed: the last step is to do nothing, never to exit (NAV-03).
 */
object BackPriority {
    enum class Action {
        DISMISS_OVERLAY,
        CANCEL_PLACEMENT,
        RESTORE_DRAWING_TOOL,
        EXIT_WORKSHOP,
        RETURN_FROM_LINK,
        CLEAR_FOCUS,
        GO_BACK,
        NOTHING,
    }

    data class State(
        /** A temporary overlay: the open bag, the book picker, a dropdown, the stationery bench. */
        val overlay: Boolean = false,
        /** A clipping or picture is being placed (Phase 2). */
        val placement: Boolean = false,
        /** The arrange/select tool is active (Phase 2). */
        val arrangeTool: Boolean = false,
        /** The bag workshop or the book-creation workshop is open. */
        val workshop: Boolean = false,
        /** The latest history hop was an explicit link (Phase 2). */
        val linkHop: Boolean = false,
        /** An annotation is focused or armed. */
        val focused: Boolean = false,
        val history: Boolean = false,
    )

    fun decide(s: State): Action = when {
        s.overlay -> Action.DISMISS_OVERLAY
        s.placement -> Action.CANCEL_PLACEMENT
        s.arrangeTool -> Action.RESTORE_DRAWING_TOOL
        s.workshop -> Action.EXIT_WORKSHOP
        s.linkHop -> Action.RETURN_FROM_LINK
        s.focused -> Action.CLEAR_FOCUS
        s.history -> Action.GO_BACK
        else -> Action.NOTHING
    }
}
