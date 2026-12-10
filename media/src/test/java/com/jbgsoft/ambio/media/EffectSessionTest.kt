package com.jbgsoft.ambio.media

import android.app.Application
import android.content.Intent
import android.media.audiofx.AudioEffect
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.ForwardingAudioOutputProvider
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Equalizer apps find Ambio's audio only through these two broadcasts (#27), and
 * MusicFX, the AOSP equalizer, reads exactly these extras: the session to attach
 * to, the package that owns it, and the content type.
 */
// SDK pinned to 34: Robolectric 4.16.1 supports at most 36, and its API 36
// shadow needs Java 21 while this toolchain is 17.
@OptIn(markerClass = [UnstableApi::class])
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EffectSessionTest {

    private val app: Application = ApplicationProvider.getApplicationContext()

    private fun sent(): List<Intent> = shadowOf(app).broadcastIntents

    @Test
    fun `opening announces the session to equalizer apps`() {
        EffectSession(app, id = 4242).open()

        val intent = sent().single()
        assertThat(intent.action).isEqualTo(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION)
        assertThat(intent.getIntExtra(AudioEffect.EXTRA_AUDIO_SESSION, -1)).isEqualTo(4242)
        assertThat(intent.getStringExtra(AudioEffect.EXTRA_PACKAGE_NAME)).isEqualTo(app.packageName)
        assertThat(intent.getIntExtra(AudioEffect.EXTRA_CONTENT_TYPE, -1))
            .isEqualTo(AudioEffect.CONTENT_TYPE_MUSIC)
    }

    @Test
    fun `closing tells them the same session is gone`() {
        EffectSession(app, id = 4242).close()

        val intent = sent().single()
        assertThat(intent.action).isEqualTo(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION)
        assertThat(intent.getIntExtra(AudioEffect.EXTRA_AUDIO_SESSION, -1)).isEqualTo(4242)
        assertThat(intent.getStringExtra(AudioEffect.EXTRA_PACKAGE_NAME)).isEqualTo(app.packageName)
    }

    @Test
    fun `the broadcasts are not limited to Ambio's own package`() {
        // The receivers belong to other apps: a broadcast scoped to this package,
        // as ACTION_PLAYBACK_CHANGED is, would reach no equalizer at all.
        EffectSession(app, id = 4242).open()

        assertThat(sent().single().`package`).isNull()
    }

    @Test
    fun `a track hands ExoPlayer's audio sink the provider that opens the shared session`() {
        // The test above proves the provider rewrites the session; this one proves the
        // track actually installs it. Without it a refactor, or a Media3 upgrade that
        // routes the provider differently, would put every track back in a session of
        // its own: the mix would still play and every other test would still pass.
        //
        // The sink receives the provider by a renderer message on the playback thread
        // and leaves it untouched until a format is configured, so the one call it is
        // sure to make on it without playing anything is release(), when the player
        // is released. ExoPlayer's release waits for the playback thread, so the call
        // has happened by the time track.release() returns.
        var installed: RecordingOutputProvider? = null
        val track = ExoPlayerSoundTrack(app, sharedSessionId = 4242) { provider ->
            RecordingOutputProvider(provider).also { installed = it }
        }
        val provider = checkNotNull(installed) { "the track built no output provider" }

        track.release()

        assertThat(provider.released).isTrue()
        val asked = AudioOutputProvider.FormatConfig.Builder(pcm()).setAudioSessionId(99).build()
        assertThat(provider.getOutputConfig(asked).audioSessionId).isEqualTo(4242)
    }

    @Test
    fun `a track with no shared session leaves ExoPlayer's output alone`() {
        var built = false
        ExoPlayerSoundTrack(app, sharedSessionId = null) { built = true; it }.release()

        assertThat(built).isFalse()
    }

    private class RecordingOutputProvider(provider: AudioOutputProvider) :
        ForwardingAudioOutputProvider(provider) {
        @Volatile var released = false

        override fun release() {
            released = true
            super.release()
        }
    }

    private fun pcm(): Format = Format.Builder()
        .setSampleMimeType(MimeTypes.AUDIO_RAW)
        .setPcmEncoding(C.ENCODING_PCM_16BIT)
        .setChannelCount(2)
        .setSampleRate(44_100)
        .build()

    @Test
    fun `a track opens in the shared session whatever session the player asks for`() {
        // ExoPlayer hands the sink a session of its own making (see ExoPlayerSoundTrack);
        // what reaches AudioTrack.Builder.setSessionId is the output config's.
        val provider = SharedSessionOutputProvider(app, sessionId = 4242)
        try {
            val asked = AudioOutputProvider.FormatConfig.Builder(pcm()).setAudioSessionId(99).build()
            assertThat(provider.getOutputConfig(asked).audioSessionId).isEqualTo(4242)
        } finally {
            provider.release()
        }
    }
}
