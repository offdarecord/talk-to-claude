package personal.cartalk.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * The projects in Claude's own list, so that a new one shows up in the car by itself. This app can't go online, so it
 * reads them off Claude's screen: all of them when asked to or when the car connects, and the ones in view whenever
 * the list happens to be open.
 *
 * Call it from one thread only, like [Talk].
 */
class ProjectList(
    private val phone: Phone,
    private val car: Car,
    private val options: Options,
    private val scope: CoroutineScope,
    private val now: () -> Long,
    private val talking: () -> Boolean,
    private val log: (String) -> Unit,
) {
    data class State(val projects: List<Project>, val updating: Boolean = false, val problem: String = "")

    private val _state = MutableStateFlow(State(options.listed))
    val state: StateFlow<State> = _state.asStateFlow()

    private var job: Job? = null
    private var glance: Job? = null
    private var connecting: Job? = null
    private var nextGlance = 0L
    private var updatedAt: Long? = null

    /** The car's screen came on. */
    fun carConnected() {
        if (connecting?.isActive == true) return
        connecting = scope.launch {
            delay(SETTLE_IN)
            val recent = updatedAt?.let { now() - it < RECENT } ?: false
            if (!recent && phone.helperOn && !phone.locked && car.connectedNow()) update()
        }
    }

    /** Opens Claude's list and reads all of it. */
    fun update() {
        if (job?.isActive == true || talking()) return
        val trouble = when {
            !phone.claudeInstalled -> "The Claude app isn't installed"
            !phone.helperOn -> "When parked, turn on the helper in Talk to Claude"
            phone.locked -> "When parked, unlock your phone, then try again"
            !phone.open(Opening.CURRENT_CHAT) -> "Android wouldn't open Claude"
            else -> null
        }
        if (trouble != null) return done(trouble)
        log("Updating the project list")
        _state.value = _state.value.copy(updating = true, problem = "")
        job = scope.launch {
            val found = read()
            // A conversation needs Claude's screen for itself, so it ends this.
            if (found == null) return@launch done(if (talking()) "" else "Couldn't read Claude's project list")
            updatedAt = now()
            keep(found)
            done("")
        }
    }

    /** Claude's screen changed. A project that wasn't there before is added. Only a full [update] takes any away. */
    fun claudeChanged() {
        if (glance?.isActive == true || job?.isActive == true || talking()) return
        glance = scope.launch {
            delay(maxOf(GLANCE_AFTER, nextGlance - now()))
            nextGlance = now() + GLANCE_EVERY
            if (job?.isActive == true || talking()) return@launch
            val seen = phone.claudeScreen().projectList?.names.orEmpty()
            val known = options.listed.map { it.name }
            if (seen.any { it !in known }) keep(seen + known.filter { it !in seen })
        }
    }

    /** All names in Claude's order, or null if the list didn't show up or never stopped loading. */
    private suspend fun read(): List<String>? {
        val tab = ProjectsTab(phone, now)
        val until = now() + GIVE_UP_AFTER
        val found = LinkedHashSet<String>()
        var before: List<String>? = null
        while (now() < until && !tab.lost) {
            delay(TICK)
            if (talking()) return null
            val screen = phone.claudeScreen()
            if (!tab.reached(screen)) continue
            val names = screen.projectList?.names.orEmpty()
            // Wait for the rows to load and to stop moving.
            val settled = names.isNotEmpty() && names == before
            before = names
            if (!settled) continue
            if (tab.atTop) found += names
            val wasAtTop = tab.atTop
            val more = tab.scroll(screen)
            if (!wasAtTop && tab.atTop) found += names
            if (!more) return found.toList()
            before = null
        }
        return null
    }

    private fun keep(names: List<String>) {
        log("Claude's list has ${names.size} projects") // never the names, the log can be shared
        options.listed = names.map(Project::listed)
        _state.value = _state.value.copy(projects = options.listed)
    }

    private fun done(problem: String) {
        if (problem.isNotEmpty()) log("Project list: $problem")
        _state.value = _state.value.copy(updating = false, problem = problem)
    }

    private companion object {
        const val TICK = 400L
        const val GIVE_UP_AFTER = 45_000L
        const val GLANCE_AFTER = 800L
        const val GLANCE_EVERY = 3000L

        /** Let the car and a "play" the driver pressed right away go first. */
        const val SETTLE_IN = 5000L

        /** Android Auto connects to the tile several times in one drive. */
        const val RECENT = 10 * 60 * 1000L
    }
}
