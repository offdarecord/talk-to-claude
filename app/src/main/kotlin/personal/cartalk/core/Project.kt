package personal.cartalk.core

/** A project in Claude that the driver pinned to the car's screen. [name] is how Claude shows it. */
data class Project(val id: String, val name: String) {
    val link get() = "https://claude.ai/project/$id"

    companion object {
        private const val UUID = "[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}"
        private val LINK =
            Regex("(?:https?://)?(?:www\\.)?claude\\.ai/project/($UUID)(?:[/?#].*)?", RegexOption.IGNORE_CASE)
        private val SAVED = Regex("($UUID) (.+)")
        private val whitespace = Regex("\\s+")

        /** Null if there is no name or [link] isn't a link to a project. Only the project's id is kept from it. */
        fun from(name: String, link: String): Project? {
            val id = LINK.matchEntire(link.trim())?.groupValues?.get(1)?.lowercase() ?: return null
            val tidy = name.trim().replace(whitespace, " ")
            return if (tidy.isEmpty()) null else Project(id, tidy)
        }

        /** One project per line. Names never contain a line break, [from] removes them. */
        fun save(projects: List<Project>) = projects.joinToString("\n") { "${it.id} ${it.name}" }

        fun load(saved: String): List<Project> = saved.lines().mapNotNull { line ->
            SAVED.matchEntire(line)?.let { Project(it.groupValues[1], it.groupValues[2]) }
        }
    }
}
