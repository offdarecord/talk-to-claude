package personal.cartalk

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.MediaDescription
import android.media.MediaMetadata
import android.media.browse.MediaBrowser.MediaItem
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.service.media.MediaBrowserService
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import personal.cartalk.core.Options
import personal.cartalk.core.ProjectList
import personal.cartalk.core.Talk
import personal.cartalk.core.Talk.Phase

/**
 * The tile on the car's screen. Android Auto shows sideloaded apps on a real car only if they are media apps, so this
 * is one, with a few items to choose from and a pause button that ends the conversation. It never plays any sound.
 */
class CarTileService : MediaBrowserService() {
    private lateinit var tile: TileSession
    private val scope = MainScope()

    override fun onCreate() {
        super.onCreate()
        tile = TileSession(this, app.talk, app.options, app.projects)
        sessionToken = tile.token
        running = this
        scope.launch {
            app.projects.state.map { it.projects }.distinctUntilChanged().drop(1)
                .collect { notifyChildrenChanged(PROJECTS_TAB) }
        }
    }

    override fun onDestroy() {
        if (running === this) running = null
        scope.cancel()
        tile.release()
        super.onDestroy()
    }

    override fun onGetRoot(who: String, uid: Int, hints: Bundle?): BrowserRoot? {
        val allowed = who in CALLERS || who == packageName || uid == Process.SYSTEM_UID
        // "Recent" asks for something to resume after a restart. There is nothing.
        if (!allowed || hints?.getBoolean(BrowserRoot.EXTRA_RECENT) == true) return null
        Report.add("Car screen connected: $who")
        if (who == AndroidPhone.ANDROID_AUTO) app.projects.carConnected()
        val style = Bundle()
        style.putBoolean("android.media.browse.CONTENT_STYLE_SUPPORTED", true)
        style.putInt("android.media.browse.CONTENT_STYLE_PLAYABLE_HINT", 2) // big tiles
        style.putInt("android.media.browse.CONTENT_STYLE_BROWSABLE_HINT", 1)
        return BrowserRoot(ROOT, style)
    }

    override fun onLoadChildren(parent: String, result: Result<List<MediaItem>>) {
        result.sendResult(
            when (parent) {
                ROOT -> listOf(
                    item(TAB, "Claude", null, R.drawable.ic_talk, MediaItem.FLAG_BROWSABLE),
                    item(PROJECTS_TAB, "Projects", null, R.drawable.ic_projects, MediaItem.FLAG_BROWSABLE),
                )
                TAB -> listOf(
                    item(NEW_CHAT, "Talk to Claude", "New chat", R.drawable.art_talk, MediaItem.FLAG_PLAYABLE),
                    item(CURRENT_CHAT, "Keep talking", "Last open chat", R.drawable.art_continue, MediaItem.FLAG_PLAYABLE),
                ) + app.options.pinned.map {
                    item(PROJECT + it.id, it.name, "Pinned project", R.drawable.art_project, MediaItem.FLAG_PLAYABLE)
                }
                // The button goes first, a long list would hide it.
                PROJECTS_TAB -> listOf(
                    item(REFRESH, "Refresh", "Read the list in Claude again", R.drawable.art_refresh, MediaItem.FLAG_PLAYABLE),
                ) + app.projects.state.value.projects.map {
                    item(PROJECT + it.id, it.name, null, R.drawable.art_project, MediaItem.FLAG_PLAYABLE)
                }
                else -> emptyList()
            },
        )
    }

    private fun item(id: String, title: String, subtitle: String?, icon: Int, flag: Int): MediaItem {
        val description = MediaDescription.Builder()
            .setMediaId(id)
            .setTitle(title)
            .setSubtitle(subtitle)
            .setIconBitmap(picture(icon, 256))
        return MediaItem(description.build(), flag)
    }

    companion object {
        private const val ROOT = "root"
        private const val TAB = "claude"
        private const val PROJECTS_TAB = "projects"
        private var running: CarTileService? = null

        /** Shows a change to the pinned projects on a car screen that is already connected. */
        fun pinsChanged() {
            running?.notifyChildrenChanged(TAB)
        }

        private val CALLERS = setOf(
            AndroidPhone.ANDROID_AUTO,
            "com.google.android.googlequicksearchbox",
            "com.google.android.mediasimulator",
        )
    }
}

private const val NEW_CHAT = "new"
private const val CURRENT_CHAT = "current"
private const val PROJECT = "project:"
private const val REFRESH = "refresh"

/** Android's media controls and the conversation they operate, independent of the browser connection. */
internal class TileSession(
    context: Context,
    private val talk: Talk,
    private val options: Options,
    private val projects: ProjectList,
) {
    private val scope = MainScope()
    private val session = MediaSession(context, "TalkToClaude")
    private val connectedAt = SystemClock.elapsedRealtime()
    private var ignoredOnePlay = false

    /** The driver pressed Refresh last, so say how that goes. */
    private var refreshing = false
    private val newArt by lazy { context.picture(R.drawable.art_talk, 320) }
    private val currentArt by lazy { context.picture(R.drawable.art_continue, 320) }
    private val projectArt by lazy { context.picture(R.drawable.art_project, 320) }
    val token: MediaSession.Token get() = session.sessionToken

    init {
        session.setCallback(Buttons())
        show(talk.state.value, projects.state.value)
        session.isActive = true
        scope.launch { combine(talk.state, projects.state, ::Pair).collect { (talk, list) -> show(talk, list) } }
    }

    fun release() {
        scope.cancel()
        session.release()
    }

    private fun show(state: Talk.State, list: ProjectList.State) {
        if (state.busy) refreshing = false
        val project = state.project
        val (id, art) = when {
            project != null -> PROJECT + project.id to projectArt
            state.fresh -> NEW_CHAT to newArt
            else -> CURRENT_CHAT to currentArt
        }
        val (title, subtitle, playback) = if (refreshing) when {
            list.updating -> Triple("Updating projects", "One moment", PlaybackState.STATE_BUFFERING)
            list.problem.isNotEmpty() -> Triple("Projects", list.problem, PlaybackState.STATE_ERROR)
            else -> Triple("Projects updated", "${list.projects.size} in the list", PlaybackState.STATE_PAUSED)
        } else when (state.phase) {
            Phase.STARTING -> Triple("Opening Claude", project?.name ?: "One moment", PlaybackState.STATE_BUFFERING)
            Phase.TALKING ->
                Triple(project?.name ?: "Talking to Claude", "Press pause to stop", PlaybackState.STATE_PLAYING)
            Phase.PROBLEM -> Triple(TITLE, state.detail, PlaybackState.STATE_ERROR)
            Phase.IDLE, Phase.STOPPING ->
                Triple(TITLE, state.detail.ifEmpty { "Press play to start" }, PlaybackState.STATE_PAUSED)
        }
        session.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_MEDIA_ID, id)
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, subtitle)
                .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, subtitle)
                .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, -1)
                .build(),
        )
        val playbackState = PlaybackState.Builder()
            .setActions(ACTIONS)
            .setState(playback, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 0f)
        if (playback == PlaybackState.STATE_ERROR) playbackState.setErrorMessage(subtitle)
        session.setPlaybackState(playbackState.build())
    }

    private inner class Buttons : MediaSession.Callback() {
        override fun onPlayFromMediaId(id: String, extras: Bundle?) {
            if (id == REFRESH) {
                Report.add("Car: chose $id")
                refreshing = true
                projects.update()
                return show(talk.state.value, projects.state.value)
            }
            val chosen = (options.pinned + options.listed).find { PROJECT + it.id == id }
            // A link opens faster than looking through the list.
            val project = options.pinned.find { it.name == chosen?.name } ?: chosen
            if (id != NEW_CHAT && id != CURRENT_CHAT && project == null) return
            Report.add("Car: chose " + if (project != null) "a project" else id)
            talk.start(fresh = id != CURRENT_CHAT, project)
        }

        override fun onPlayFromSearch(query: String?, extras: Bundle?) {
            Report.add("Car: asked for by voice")
            talk.start(fresh = true)
        }

        override fun onPlay() {
            when {
                !ignoredOnePlay && SystemClock.elapsedRealtime() - connectedAt < IGNORE_PLAY_FOR -> {
                    ignoredOnePlay = true
                    Report.add("Car: ignored play just after connecting")
                }
                talk.state.value.phase == Phase.TALKING -> {
                    Report.add("Car: play during the conversation, resuming Claude")
                    talk.resumeNow()
                }
                !talk.plainPlayAllowed -> Report.add("Car: ignored play from ${who()}")
                else -> {
                    Report.add("Car: play from ${who()}")
                    talk.start(fresh = true)
                }
            }
        }

        // The driver's button sends Pause even while the tile says "Opening Claude".
        override fun onPause() = end("pause")

        override fun onStop() = end("stop")

        private fun end(what: String) {
            if (!talk.busy) return
            Report.add("Car: $what from ${who()}")
            talk.stop()
        }

        /** Which app sent the command, to tell the car apart from the phone's own media controls. */
        private fun who() = try {
            session.currentControllerInfo.packageName
        } catch (_: RuntimeException) {
            "unknown"
        }
    }

    private companion object {
        const val TITLE = "Talk to Claude"

        /** Android Auto can press play by itself when a drive starts. That must never start Claude. */
        const val IGNORE_PLAY_FOR = 3000

        const val ACTIONS = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP or
            PlaybackState.ACTION_PLAY_FROM_MEDIA_ID or PlaybackState.ACTION_PLAY_FROM_SEARCH
    }
}

private fun Context.picture(id: Int, size: Int): Bitmap {
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val drawable = checkNotNull(getDrawable(id))
    drawable.setBounds(0, 0, size, size)
    drawable.draw(Canvas(bitmap))
    return bitmap
}
