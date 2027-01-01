package personal.cartalk.core

/**
 * Finds its way to the Projects tab in Claude and through the list there. Android doesn't say when a screen has
 * settled, so call it over and over with what Claude shows now. It waits by itself between two presses.
 */
class ProjectsTab(private val phone: Phone, private val now: () -> Long) {
    private var nextPress = Long.MIN_VALUE
    private var backs = 0
    private var scrolls = 0
    private var upwards = true

    /** Nothing more can be tried. */
    var lost = false
        private set

    /** True once the list is on the screen. Until then this presses what leads there. */
    fun reached(screen: ClaudeScreen): Boolean {
        if (screen.projectList != null) return true
        if (lost || screen.isEmpty || now() < nextPress) return false
        nextPress = now() + PAUSE
        val end = screen.endButton
        val tab = screen.projectsTab
        when {
            // Another conversation's voice mode covers everything.
            screen.voiceOpen && end != null -> phone.press(end)
            tab != null -> phone.press(tab)
            // A chat or a project's page is on top of the tabs or of the list.
            backs < MAX_BACKS -> {
                backs++
                phone.goBack()
            }
            else -> lost = true
        }
        return false
    }

    /** The list may have been left halfway. This is true once it is back at its top. */
    val atTop get() = !upwards

    /** Scrolls on, first up to the top and then down. False if the list has been seen to its end. */
    fun scroll(screen: ClaudeScreen): Boolean {
        val list = screen.projectList?.scroller
        if (list == null || scrolls >= MAX_SCROLLS) {
            upwards = false
            return false
        }
        scrolls++
        if (upwards) {
            if (phone.scroll(list, forward = false)) return true
            upwards = false
        }
        return phone.scroll(list, forward = true)
    }

    private companion object {
        const val PAUSE = 1200L
        const val MAX_BACKS = 4
        const val MAX_SCROLLS = 60
    }
}
