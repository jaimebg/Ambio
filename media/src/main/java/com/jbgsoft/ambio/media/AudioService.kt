package com.jbgsoft.ambio.media

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Bundle
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionCommands
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Opted in wholesale rather than at each call site: MixPlayer, the SimpleBasePlayer
 * it extends and SessionError are all @UnstableApi in Media3 1.10.1.
 *
 * @OptIn rather than @UnstableApi: the latter would mark AudioService itself as
 * unstable and force the same marker onto AudioServiceConnection, and from there
 * onto every caller of it.
 */
@OptIn(markerClass = [UnstableApi::class])
@AndroidEntryPoint
class AudioService : MediaSessionService() {

    private var mediaSession: MediaSession? = null
    private lateinit var player: MixPlayer

    /** Null if the system had no session to give; then no equalizer is offered one. */
    private var effectSession: EffectSession? = null

    @Inject
    lateinit var mixSource: MixSource

    private val serviceScope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    /**
     * Pauses the whole mix when the audio output stops being a private one — headphones
     * unplugged, Bluetooth headset disconnected.
     *
     * This lives here rather than in MixPlayer for two reasons. It is a *broadcast*, not
     * an audio-focus change: unplugging a headset never fires OnAudioFocusChangeListener,
     * so MixPlayer's focus handling cannot see it and does not cover it. And receiving a
     * broadcast needs a Context, which MixPlayer deliberately does not take — AudioService
     * already has one.
     *
     * One receiver for the whole mix, not one per track: five ExoPlayers each pausing
     * themselves would be five uncoordinated decisions about a single logical playback.
     */
    private val becomingNoisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                player.pause()
            }
        }
    }

    private fun broadcastPlayback(isPlaying: Boolean) {
        sendBroadcast(
            Intent(ACTION_PLAYBACK_CHANGED)
                .setPackage(packageName)
                .putExtra(EXTRA_IS_PLAYING, isPlaying)
        )
    }

    private val playbackBroadcaster = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) = broadcastPlayback(isPlaying)
    }

    override fun onCreate() {
        super.onCreate()

        // One session for the service's lifetime, shared by every track the mix ever
        // creates, and announced before the first of them plays (#27).
        val effects = EffectSession.create(this)
        effectSession = effects
        player = MixPlayer(
            mainLooper,
            { ExoPlayerSoundTrack(this, effects?.id) },
            AndroidAudioFocus(this),
            ::loadStoredMixAndPlay
        )
        effects?.open()
        player.addListener(playbackBroadcaster)

        // NOT_EXPORTED: ACTION_AUDIO_BECOMING_NOISY is a protected broadcast, so only the
        // system can ever send it — and protected system broadcasts still reach a
        // not-exported receiver. Nothing legitimate is turned away by refusing other apps.
        ContextCompat.registerReceiver(
            this,
            becomingNoisyReceiver,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )

        // Create PendingIntent to launch MainActivity when notification is tapped
        // This is required for Media3 to properly manage foreground service and notifications
        val sessionActivityPendingIntent = packageManager?.getLaunchIntentForPackage(packageName)?.let { intent ->
            PendingIntent.getActivity(
                this,
                0,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        mediaSession = MediaSession.Builder(this, player)
            .setCallback(MediaSessionCallback())
            .apply {
                sessionActivityPendingIntent?.let { setSessionActivity(it) }
            }
            .build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val result = super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_PLAY_STORED_MIX) {
            // The service registers a session only when onGetSession hands it to a binding
            // controller. Started by a bare action nothing binds, so without this the
            // notification manager never attaches, startForeground never runs, and the
            // system kills the service after the deadline.
            mediaSession?.let { addSession(it) }
            if (player.playbackState == Player.STATE_IDLE) loadStoredMixAndPlay() else player.play()
        }
        return result
    }

    /**
     * Called to fill an empty player before playing it. Two callers reach it: the tile's
     * ACTION_PLAY_STORED_MIX start in onStartCommand — the real cold-start path, the app
     * not running at all — and MixPlayer's onPlayRequestedWithEmptyMix hook, an in-app
     * play arriving at an already-running player that holds nothing.
     *
     * Starting the service is not enough on its own: it comes up empty, and an empty
     * player publishes an empty timeline, so Media3 shows no notification, so
     * startForeground() is never called, so the system kills the process with
     * ForegroundServiceDidNotStartInTimeException. Loading the mix is what closes that
     * chain.
     *
     * mixSource.currentMix() reads a DataStore-backed preferences file; a corrupted
     * file or a disk error surfaces as an exception there, not as an empty list. Left
     * uncaught, that would propagate out of this coroutine (a bare SupervisorJob, no
     * CoroutineExceptionHandler) and crash the process — the same class of failure
     * this method exists to close, just triggered by I/O instead of a cold start.
     * stopSelf() is the same fallback as the empty-mix case, since a service that
     * cannot learn what to play cannot honor a startForeground() deadline either.
     */
    private fun loadStoredMixAndPlay() {
        serviceScope.launch {
            val mix = try {
                mixSource.currentMix()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to read the stored mix; stopping", e)
                stopSelf()
                return@launch
            }
            if (mix.entries.isEmpty()) {
                // Should not happen — the repository never yields an empty mix — but the
                // bug this guards against was a service waiting forever for a
                // startForeground that could not come. Stopping is the difference between
                // a no-op and a system-level crash.
                stopSelf()
                return@launch
            }
            // Empty title, deliberately: media cannot see sound names — they are string
            // resources in core:data, which this module is not allowed to reach — and the
            // notification's text is not what this fix is about. The app overwrites it with
            // a real title the moment it next pushes a mix. The colours do come through:
            // a tile start is exactly when the card is looked at without the app open.
            player.setMix(mix.entries, "", mix.colors)
            player.play()
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        return mediaSession
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // The tile's trampoline activity lives in its own task and finishes the moment it
        // has started this service, so its task is removed while the stored mix is still
        // loading. That removal says nothing about what the user wants; only the app's
        // own task does.
        if (rootIntent?.hasCategory(CATEGORY_TILE_TRAMPOLINE) == true) {
            Log.d(TAG, "Trampoline task removed; ignoring")
            return
        }
        val player = mediaSession?.player
        if (player?.playWhenReady == false || player?.mediaItemCount == 0) {
            Log.d(TAG, "Task removed with nothing playing; stopping")
            stopSelf()
        }
    }

    override fun onDestroy() {
        // The last thing this service says. Without it the tile keeps showing Active
        // over a service that no longer exists, and keeps showing it forever.
        broadcastPlayback(false)
        unregisterReceiver(becomingNoisyReceiver)
        serviceScope.cancel()
        mediaSession?.run {
            player.release()
            release()
            mediaSession = null
        }
        effectSession?.close()
        effectSession = null
        super.onDestroy()
    }

    private inner class MediaSessionCallback : MediaSession.Callback {

        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo
        ): MediaSession.ConnectionResult {
            val commands = SessionCommands.Builder()
                .add(SessionCommand(MixCommands.SET_MIX, Bundle.EMPTY))
                .build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(commands)
                .build()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle
        ): ListenableFuture<SessionResult> {
            when (customCommand.customAction) {
                MixCommands.SET_MIX -> if (!applySetMix(player, args)) {
                    // Refused, not applied: a bundle we cannot read must leave the mix
                    // alone rather than resolve to "no sounds" and silence everything.
                    Log.w(TAG, "Ignoring malformed ${MixCommands.SET_MIX}")
                    return Futures.immediateFuture(
                        SessionResult(SessionError.ERROR_BAD_VALUE)
                    )
                }
                // @SessionResult.Code is declared in terms of SessionError's constants in
                // 1.10.1; SessionResult.RESULT_ERROR_NOT_SUPPORTED holds the same value
                // but is outside the IntDef, and lint rejects it.
                else -> return Futures.immediateFuture(
                    SessionResult(SessionError.ERROR_NOT_SUPPORTED)
                )
            }
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }

        override fun onDisconnected(
            session: MediaSession,
            controller: MediaSession.ControllerInfo
        ) {
            // See shouldStopOnDisconnect for what counts as silent, and whose leaving counts.
            if (shouldStopOnDisconnect(
                    isAppController = controller.packageName == packageName,
                    isNotificationController = session.isMediaNotificationController(controller),
                    playbackState = session.player.playbackState,
                    playWhenReady = session.player.playWhenReady
                )
            ) {
                Log.d(TAG, "The app left a silent player; stopping")
                // Not stopSelf(): Media3 holds a paused service in the foreground for ten
                // minutes (DEFAULT_FOREGROUND_SERVICE_TIMEOUT_MS) so it can be resumed,
                // and a foreground service shrugs stopSelf() off. This drops that hold
                // first. On an idle player it comes to the same thing.
                pauseAllPlayersAndStopSelf()
            }
        }
    }

    companion object {
        private const val TAG = "AudioService"

        /**
         * Broadcast when playback starts or stops, and once more as the service dies.
         *
         * A broadcast rather than a direct call because media must not depend on any
         * feature module: it declares no project dependencies at all today, and
         * feature:tile already depends on this module for these constants — a direct
         * call the other way would create a cycle.
         */
        const val ACTION_PLAYBACK_CHANGED = "com.jbgsoft.ambio.PLAYBACK_CHANGED"
        const val EXTRA_IS_PLAYING = "is_playing"

        // The tile's cold-start path; a media-button intent cannot do this because Media3
        // intercepts play on an empty player before it reaches MixPlayer.
        const val ACTION_PLAY_STORED_MIX = "com.jbgsoft.ambio.PLAY_STORED_MIX"

        // Carried by the intent that launches the tile's trampoline activity; onTaskRemoved
        // uses it to recognise that task, whose removal means nothing about the user's
        // intent.
        const val CATEGORY_TILE_TRAMPOLINE = "com.jbgsoft.ambio.category.TILE_TRAMPOLINE"
    }
}
