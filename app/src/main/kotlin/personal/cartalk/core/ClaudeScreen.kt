package personal.cartalk.core

import java.util.Locale

/** Finds the few controls this app may press on Claude's screen. Always by wording, never by position alone. */
class ClaudeScreen(private val roots: List<UiNode> = emptyList()) {
    private val all = roots.flatMap { it.all() }
    private val voiceWindows by lazy {
        roots.filter { root -> root.all().any { voiceControl(clean(it.label)) != null } }
    }

    /** Claude isn't on the phone's screen. */
    val isEmpty get() = all.isEmpty()

    /** A deep link can briefly show the previous conversation, which also has a Voice Mode button. */
    val newChat: ClaudeScreen? by lazy { newChatRoots.firstOrNull()?.let { ClaudeScreen(listOf(it)) } }

    private val newChatRoots by lazy {
        roots.filter { root ->
            val labels = root.all().map { clean(it.label) }.toSet()
            "talk with claude" in labels || ("ask claude" in labels && "incognito chat" in labels)
        }
    }

    /** Claude's list of projects, if it is on the screen. */
    val projectList: ProjectRows? by lazy {
        roots.firstOrNull { root -> root.visible().any { clean(it.label) == "search projects" } }?.let(::ProjectRows)
    }

    /** The rows in view. One row is a single button that says "Name, Pinned, Private project, 4 days ago". */
    class ProjectRows(root: UiNode) {
        private val rows = root.visible().filter { it.clickable && it.enabled }
            .mapNotNull { node -> nameIn(node.label)?.let { it to node } }.toList()
        val names = rows.map { it.first }.distinct()

        /** The part that scrolls, or null if everything fits. */
        val scroller = root.visible().filter { it.scrollable && it.height > it.width / 2 }.maxByOrNull { it.area }

        fun row(name: String) = rows.firstOrNull { clean(it.first) == clean(name) }?.second
    }

    /** The tab at the bottom that leads to the list. Null while it is selected, because then it can't be pressed. */
    val projectsTab: UiNode? by lazy {
        all.filter { clean(it.label) == "projects" }
            .mapNotNull { node -> node.andParents().take(2).firstOrNull { it.clickable && it.enabled } }
            .maxByOrNull { it.centerY }
    }

    /**
     * The page of the project called [name]. The link can briefly show the previous conversation first, which may
     * even be in the same project, so anything with messages in it doesn't count. Neither does the home screen.
     */
    fun projectPage(name: String): ClaudeScreen? = roots.firstOrNull { root ->
        root !in newChatRoots && !root.hasMessages() &&
            root.visible().any { clean(it.label) == clean(name) || clean(it.text) == clean(name) }
    }?.let { ClaudeScreen(listOf(it)) }

    /**
     * The page of the newer kind of project called [name]. It is a chat itself, so it can have messages. The name in
     * the title bar isn't enough, because a chat can be called the same. Only a project has an overview.
     */
    fun threadedProjectPage(name: String): ClaudeScreen? = roots.firstOrNull { root ->
        val titleBar = root.visible().filter { it.centerY < root.top + root.height / 6 }.toList()
        root !in newChatRoots && titleBar.any { clean(it.label) == "open overview" } &&
            titleBar.any { clean(it.label) == clean(name) || clean(it.text) == clean(name) }
    }?.let { ClaudeScreen(listOf(it)) }

    /**
     * A chat with nothing in it yet. It doesn't say which project it's in, so only trust it after opening it. Never
     * the home screen, whose button says "Talk with Claude".
     */
    val emptyChat: ClaudeScreen? by lazy {
        roots.firstOrNull { root ->
            !root.hasMessages() && root.all().none { clean(it.label) == "talk with claude" } &&
                ClaudeScreen(listOf(root)).voiceButton != null
        }
            ?.let { ClaudeScreen(listOf(it)) }
    }

    /**
     * Starts a chat on a project's page, on versions that have no voice button there. An untitled chat in the
     * project's list can be called "New chat" too. The button sits below the list, so the lowest one wins.
     */
    val newSessionButton: UiNode? get() = lowest(setOf("new session")) ?: lowest(setOf("new chat"))

    /** A chat behind the voice sheet can quote the banner. Require a separate control on the same compact card. */
    val banner: UiNode? by lazy {
        voiceWindows.asSequence().flatMap { it.all() }
            .filter { it.width > 0 && it.height > 0 && (isBanner(it.text) || isBanner(it.label)) }
            .filter { text ->
                text.andParents().take(5).takeWhile { it.height <= text.height * 3 }
                    .any { card -> card.all().any { it.isDismissFor(text, card) } }
            }
            .minByOrNull { it.area }
    }

    /** The control that starts voice mode. The lowest one wins, so a chat message can't be taken for it. */
    val voiceButton: UiNode? get() = lowest(VOICE)

    /** The control that leaves voice mode. Voice mode's own buttons sit along the bottom, so the lowest one wins. */
    val endButton: UiNode? get() = lowest(END)

    /** Voice mode is open, going by controls that only voice mode has. */
    val voiceOpen get() = voiceWindows.isNotEmpty()

    /** Only fixed control names may reach the report or Android log. Labels can contain chat titles. */
    fun describeButtons(): String = buildString {
        appendLine("  New chat: ${newChat != null}, voice: $voiceOpen, resume banner: ${banner != null}")
        for (node in all) {
            val name = node.controlName() ?: if (node.clickable) "(unknown)" else continue
            appendLine("  [${node.left},${node.top} ${node.width}x${node.height}] $name")
        }
    }

    private fun lowest(names: Set<String>): UiNode? =
        all.filter { clean(it.label) in names || clean(it.text) in names }
            .mapNotNull { node -> node.andParents().take(4).firstOrNull { it.clickable }?.takeIf { it.enabled } }
            .maxWithOrNull(compareBy({ it.centerY }, { it.centerX }))

    companion object {
        /** "Voice Mode" sits in a chat's message box; "Talk with Claude" on the home screen. */
        private val VOICE =
            setOf("voice mode", "talk with claude", "start voice mode", "use voice mode", "voice chat")
        private val END = setOf(
            "stop", "stop voice mode", "stop voice", "end", "end voice mode", "end voice", "end voice chat",
            "end conversation", "end chat", "exit", "exit voice mode", "leave voice mode", "close voice mode",
            "close voice", "close",
        )
        /** A name can have commas in it, so look for the last part that says what kind of project it is. */
        private val PROJECT_ROW = Regex("(.+), (?:\\p{L}+ )?project(?:, [^,]+)*", RegexOption.IGNORE_CASE)

        private fun nameIn(label: String): String? =
            PROJECT_ROW.matchEntire(label.trim().replace(whitespace, " "))?.groupValues?.get(1)?.removeSuffix(", Pinned")

        private val MESSAGE_CONTROLS = setOf("copy message", "good response", "bad response")

        private fun UiNode.hasMessages() = all().any { clean(it.label) in MESSAGE_CONTROLS }

        private val UiNode.area get() = width.toLong() * height

        /** Leaves out what is parked outside the screen, such as a closed side menu that lists projects. */
        private fun UiNode.visible() =
            all().filter { it.width > 0 && it.height > 0 && it.centerX in left..right && it.centerY in top..bottom }

        // The suffix can include the selected model or other variable text. Never log it.
        private fun voiceControl(label: String): String? = when {
            label == "audio output" -> "Audio output"
            label.startsWith("voice model") -> "Voice model"
            label.startsWith("mute claude") -> "Mute Claude"
            label.startsWith("unmute claude") -> "Unmute Claude"
            else -> null
        }

        /**
         * The element to press for the banner, or null to touch the banner's own text instead. A clickable parent
         * counts only if it is about the banner's size: pressing a whole sheet would do something else.
         */
        fun bannerButton(banner: UiNode): UiNode? =
            banner.andParents().take(5)
                .firstOrNull { it.clickable && it.enabled && it.height <= maxOf(banner.height * 3, 1) }

        private fun isBanner(s: String): Boolean {
            val text = clean(s)
            return text.length <= 90 && "tap to resume" in text && ("paused" in text || "audio" in text)
        }

        private fun UiNode.isDismissFor(message: UiNode, card: UiNode): Boolean {
            if (this === message || this === card) return false
            if (clean(label) == "dismiss") return true
            // Some versions expose the close icon only as a small button beside the pause message.
            return clickable && enabled && width in 1..card.height && height in 1..card.height &&
                left >= message.right && right <= card.right && centerY in message.top..message.bottom
        }

        private val whitespace = Regex("\\s+")
        private fun clean(s: String) = s.trim().lowercase(Locale.ROOT).replace(whitespace, " ")

        private fun UiNode.controlName(): String? = when (val name = clean(label)) {
            in VOICE -> "Voice mode"
            in END -> "End"
            "attach" -> "Attach"
            "microphone" -> "Microphone"
            "dismiss" -> "Dismiss"
            "ask claude" -> "Ask Claude"
            "incognito chat" -> "Incognito chat"
            "settings" -> "Settings"
            "new session" -> "New session"
            "new chat" -> "New chat"
            "open overview" -> "Open overview"
            "projects" -> "Projects"
            "search projects" -> "Search projects"
            "open menu" -> "Open menu"
            "go back" -> "Go back"
            "add files and more" -> "Add files and more"
            "copy message" -> "Copy message"
            "good response" -> "Good response"
            "bad response" -> "Bad response"
            else -> voiceControl(name)
        }
    }
}
