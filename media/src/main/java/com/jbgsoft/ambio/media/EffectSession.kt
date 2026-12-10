package com.jbgsoft.ambio.media

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.audiofx.AudioEffect

/**
 * The one audio session the whole mix plays in, announced so that equalizer apps
 * (the system's own, or one the user installed) can attach their effects to it.
 *
 * One session for every track, not one each: an equalizer attaches to a session,
 * so with a session per track it would shape one sound of the mix and leave the
 * others untouched. Media3 does not send these broadcasts itself, and Ambio has
 * no equalizer of its own (issue #27): this is the whole of its support for one.
 *
 * The broadcasts carry no UI and are harmless with no equalizer installed: no
 * receiver, nothing happens.
 */
class EffectSession(private val context: Context, val id: Int) {

    /** Before the first sound plays, so effects are in place when it starts. */
    fun open() = announce(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION)

    /** After the tracks are released: the equalizer can drop its effects. */
    fun close() = announce(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION)

    private fun announce(action: String) {
        context.sendBroadcast(
            Intent(action)
                .putExtra(AudioEffect.EXTRA_AUDIO_SESSION, id)
                .putExtra(AudioEffect.EXTRA_PACKAGE_NAME, context.packageName)
                .putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC)
        )
    }

    companion object {
        /**
         * A fresh session, or null if the system has none to give. Without one each
         * track keeps the session ExoPlayer generates for it, as before, and nothing
         * is announced: an equalizer could only ever reach part of the mix.
         */
        fun create(context: Context): EffectSession? =
            context.getSystemService(AudioManager::class.java)
                ?.generateAudioSessionId()
                ?.takeIf { it != AudioManager.ERROR }
                ?.let { EffectSession(context, it) }
    }
}
