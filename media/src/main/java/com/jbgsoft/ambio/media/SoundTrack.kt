package com.jbgsoft.ambio.media

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.annotation.RawRes
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.media3.exoplayer.audio.ForwardingAudioOutputProvider

/**
 * One looping ambient sound. Narrow on purpose: MixPlayer holds five of these and
 * needs exactly these five operations, so the mixing logic can be unit-tested
 * against a fake instead of against the whole Player interface.
 */
interface SoundTrack {
    fun start(@RawRes audioRes: Int)
    fun setVolume(level: Float)
    fun pause()
    fun resume()
    fun release()
}

/**
 * The real thing: one ExoPlayer looping one raw resource.
 *
 * [sharedSessionId] is the session shared by the whole mix (see EffectSession), so
 * an equalizer attached to it shapes every sound and not only one. Null keeps the
 * session ExoPlayer generates for this track alone.
 *
 * Opted in rather than marked @UnstableApi, for the reason AudioService gives:
 * the output provider API is unstable in Media3 1.10.1.
 */
@OptIn(markerClass = [UnstableApi::class])
class ExoPlayerSoundTrack internal constructor(
    private val context: Context,
    sharedSessionId: Int?,
    // For tests only: wraps the output provider this track builds, so a test can see
    // which provider ExoPlayer was given and whether its audio sink adopted it.
    decorateOutput: (AudioOutputProvider) -> AudioOutputProvider
) : SoundTrack {

    constructor(context: Context, sharedSessionId: Int? = null) : this(context, sharedSessionId, { it })

    private val player: ExoPlayer = ExoPlayer.Builder(context)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .setUsage(C.USAGE_MEDIA)
                .build(),
            // false, deliberately: MixPlayer owns focus for the whole mix. With true, each
            // of the five players requested focus for itself and evicted the others — the
            // system keeps one entry per client, so only the newest sound stayed audible.
            false
        )
        // Also false: five players each pausing on an unplugged headset is five
        // uncoordinated decisions about one mix. AudioService registers a single
        // ACTION_AUDIO_BECOMING_NOISY receiver for the whole mix instead and pauses
        // MixPlayer. Not MixPlayer's focus handling: unplugging a headset is a
        // broadcast, and it never produces an audio-focus change.
        .setHandleAudioBecomingNoisy(false)
        // Not ExoPlayer.setAudioSessionId: in Media3 1.10.1 the constructor generates a
        // session on a background thread and hands it to the renderers when done,
        // without checking whether one was set meanwhile. Set right after build(), the
        // shared session lost that race on the emulator and every track played in a
        // session of its own. The output provider is asked for each AudioTrack's
        // configuration, so the session it puts there is the one the track opens with.
        .apply {
            sharedSessionId?.let {
                setAudioOutputProvider(decorateOutput(SharedSessionOutputProvider(context, it)))
            }
        }
        .build()
        .apply { repeatMode = Player.REPEAT_MODE_ONE }

    override fun start(@RawRes audioRes: Int) {
        val uri = Uri.parse("android.resource://${context.packageName}/$audioRes")
        player.setMediaItem(MediaItem.fromUri(uri))
        player.prepare()
        player.play()
    }

    override fun setVolume(level: Float) { player.volume = level.coerceIn(0f, 1f) }
    override fun pause() { player.pause() }
    override fun resume() { player.play() }
    override fun release() { player.release() }
}

/**
 * The platform AudioTrack output, as ExoPlayer would build it by default, except
 * that every track it configures opens in [sessionId] whatever session the player
 * asks for.
 */
@OptIn(markerClass = [UnstableApi::class])
internal class SharedSessionOutputProvider(
    context: Context,
    private val sessionId: Int
) : ForwardingAudioOutputProvider(AudioTrackAudioOutputProvider.Builder(context).build()) {

    override fun getFormatSupport(config: AudioOutputProvider.FormatConfig) =
        super.getFormatSupport(config.inSharedSession())

    override fun getOutputConfig(config: AudioOutputProvider.FormatConfig) =
        super.getOutputConfig(config.inSharedSession())

    private fun AudioOutputProvider.FormatConfig.inSharedSession() =
        buildUpon().setAudioSessionId(sessionId).build()
}
