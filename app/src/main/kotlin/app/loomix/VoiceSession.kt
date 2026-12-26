package app.loomix

import android.annotation.SuppressLint
import android.content.Context
import android.media.*
import android.media.audiofx.AcousticEchoCanceler
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class VoicePhase(val caption: String) {
    Off(""), Starting("Starting…"), Listening("Listening"), Hearing("Hearing you"),
    Finalizing("Transcribing…"), Thinking("Thinking…"), Preparing("Preparing speech…"),
    Speaking("Speaking"), Muted("Microphone muted"),
}

data class VoiceState(
    val phase: VoicePhase = VoicePhase.Off,
    val amplitude: Float = 0f,
    val caption: String = "",
    val spread: Float = 0f,
    val playbackOnly: Boolean = false,
) {
    val active get() = phase != VoicePhase.Off
    val canInterrupt get() = when (phase) {
        VoicePhase.Finalizing, VoicePhase.Thinking, VoicePhase.Preparing, VoicePhase.Speaking -> true
        else -> false
    }
}

class VoiceSession(private val scope: CoroutineScope, private val chat: Conversation) {
    private val status = MutableStateFlow(VoiceState())
    val state = status.asStateFlow()
    private var audio: Job? = null
    private var turn: Job? = null
    private var speaker: AudioTrack? = null
    private var ducked = false
    private var session = 0L
    private var generation = 0L
    private var muted = false
    private val detector = TurnDetector()
    private val attributes by lazy {
        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    }

    private fun phase(value: VoicePhase) { status.value = VoiceState(value) }

    fun interrupt() {
        if (state.value.playbackOnly) end() else cancelTurn()
    }

    private fun cancelTurn() {
        generation++
        chat.clearToolActivity()
        // A cancellation on Main.immediate can release the track inline.
        // Silence and flush it while we still own it.
        speaker?.run {
            runCatching { setVolume(0f) }
            runCatching {
                pause()
                flush()
            }
        }
        speaker = null
        ducked = false
        turn?.cancel()
        turn = null
        if (state.value.active && !state.value.playbackOnly && !muted) phase(VoicePhase.Listening)
    }

    fun mute() {
        if (!state.value.active || state.value.playbackOnly) return
        muted = !muted
        interrupt()
        detector.reset()
        phase(if (muted) VoicePhase.Muted else VoicePhase.Listening)
    }

    fun end(error: String? = null) {
        session++
        cancelTurn()
        audio?.cancel()
        audio = null
        detector.reset()
        muted = false
        phase(VoicePhase.Off)
        if (error != null) chat.voiceError(error)
    }

    fun start(context: Context, speech: Speech) {
        openAudio(context, playbackOnly = false) { manager -> record(manager, speech) }
    }

    internal fun readAloud(context: Context, turn: Turn, speech: Speech) {
        val state = chat.state.value
        if (!state.canReadAloud || state.turns.lastOrNull() !== turn) return
        openAudio(context, playbackOnly = true) {
            for (part in speechSegments(turn.reply)) {
                speak(part, speech, state, ::play)
            }
        }
    }

    private fun openAudio(context: Context, playbackOnly: Boolean, run: suspend (AudioManager) -> Unit) {
        if (state.value.active || chat.state.value.pending) return
        val manager = context.applicationContext.getSystemService(AudioManager::class.java)
        val activeSession = ++session
        fun stopCurrent(reason: String) {
            if (session == activeSession) end(reason)
        }
        status.value = VoiceState(VoicePhase.Starting, playbackOnly = playbackOnly)
        audio = scope.launch {
            val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(attributes)
                .setOnAudioFocusChangeListener { if (it < 0) stopCurrent("Audio focus changed. Tap Talk to resume.") }
                .build()
            val routes = object : AudioDeviceCallback() {
                private var initial = true
                override fun onAudioDevicesAdded(devices: Array<out AudioDeviceInfo>) {
                    if (!initial) stopCurrent("Audio route changed. Tap Talk to resume.")
                    initial = false
                }
                override fun onAudioDevicesRemoved(devices: Array<out AudioDeviceInfo>) {
                    stopCurrent("Audio route changed. Tap Talk to resume.")
                }
            }
            try {
                check(manager.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
                manager.registerAudioDeviceCallback(routes, Handler(Looper.getMainLooper()))
                run(manager)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                stopCurrent((e as? ReplyFailure)?.detail ?: if (playbackOnly)
                    "Playback stopped. Check your connection and audio route."
                else "Voice stopped. Check your microphone and audio route.")
            } finally {
                manager.unregisterAudioDeviceCallback(routes)
                manager.abandonAudioFocusRequest(focus)
                if (session == activeSession) phase(VoicePhase.Off)
            }
        }
    }

    @SuppressLint("MissingPermission") // Talk requests RECORD_AUDIO before starting a session.
    private suspend fun record(manager: AudioManager, speech: Speech) {
        val mono = AudioFormat.CHANNEL_IN_MONO
        val pcm = AudioFormat.ENCODING_PCM_16BIT
        val mic = AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, 16000, mono, pcm,
            maxOf(AudioRecord.getMinBufferSize(16000, mono, pcm), FRAME * 24))
        var echo: AcousticEchoCanceler? = null
        try {
            if (AcousticEchoCanceler.isAvailable()) {
                echo = AcousticEchoCanceler.create(mic.audioSessionId)
                echo?.enabled = true
            }
            val frame = ShortArray(FRAME)
            var running = false
            var ticks = 0
            while (currentCoroutineContext().isActive) {
                if (muted) {
                    if (running) mic.stop()
                    running = false
                    delay(50)
                    continue
                }
                if (!running) {
                    mic.startRecording()
                    check(mic.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                    running = true
                    phase(VoicePhase.Listening)
                }
                if (ticks++ % 10 == 0) {
                    check(!manager.isMicrophoneMute)
                    if (Build.VERSION.SDK_INT >= 29) check(mic.activeRecordingConfiguration?.isClientSilenced != true)
                }
                val n = withContext(Dispatchers.IO) {
                    mic.read(frame, 0, FRAME, AudioRecord.READ_BLOCKING)
                }
                check(n == FRAME)
                if (muted) continue
                val clip = detector.accept(frame, speaker != null) {
                    interrupt()
                    chat.cancelText()
                    phase(VoicePhase.Hearing)
                }
                speaker?.let { track ->
                    if (ducked != detector.duckPlayback) {
                        ducked = detector.duckPlayback
                        track.setVolume(if (ducked) .22f else 1f)
                    }
                }
                if (clip != null) process(clip, speech)
            }
        } finally {
            echo?.release()
            mic.release()
        }
    }

    internal fun process(
        clip: ShortArray,
        speech: Speech,
        output: suspend (ByteArray, String) -> Unit = ::play,
    ) {
        val id = ++generation
        turn = scope.launch {
            try {
                phase(VoicePhase.Finalizing)
                val text = speech.transcribe(clip)
                ensureActive()
                if (text.isBlank() || id != generation) return@launch
                status.value = VoiceState(VoicePhase.Thinking, caption = text)
                coroutineScope {
                    val response = chat.SpokenReply(text)
                    val clauses = Channel<String>(capacity = 4)
                    launch(start = CoroutineStart.UNDISPATCHED) {
                        try {
                            response.generate { clauses.send(it) }
                        } finally {
                            clauses.close()
                        }
                    }
                    val settings = chat.state.value
                    for (part in clauses) {
                        speak(part, speech, settings, output)
                        if (id != generation) return@coroutineScope
                        response.played(part)
                        phase(VoicePhase.Thinking)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (id == generation) end((e as? ReplyFailure)?.detail ?: "Voice unavailable. You can still type.")
            } finally {
                clip.fill(0)
                if (id == generation) {
                    chat.clearToolActivity()
                    phase(VoicePhase.Listening)
                }
            }
        }
    }

    private suspend fun speak(
        part: String, speech: Speech, state: ConversationState, output: suspend (ByteArray, String) -> Unit,
    ) {
        currentCoroutineContext().ensureActive()
        status.value = VoiceState(VoicePhase.Preparing, caption = part, playbackOnly = status.value.playbackOnly)
        val spoken = state.profile.spokenText(part)
        val lang = when {
            state.preferences.language != "auto" -> state.preferences.language
            spoken.any { it in '\u0900'..'\u097F' } -> "hi-IN"
            else -> "en-IN"
        }
        val bytes = speech.synthesize(spoken, lang, state.preferences.speed / 100.0)
        try {
            currentCoroutineContext().ensureActive()
            output(bytes, part)
            currentCoroutineContext().ensureActive()
        } finally {
            bytes.fill(0)
        }
    }

    private suspend fun play(bytes: ByteArray, part: String) {
        if (bytes.isEmpty() || bytes.size % 2 != 0) throw ReplyFailure("Invalid speech audio.")
        val pcm = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val minimum = AudioTrack.getMinBufferSize(16000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val track = AudioTrack.Builder().setAudioAttributes(attributes)
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setSampleRate(16000).build())
            .setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(maxOf(minimum, 4096)).build()
        speaker = track
        try {
            // Some routes wait for a full buffer, even when the whole clip is shorter.
            // Pad only the queue. Completion and facial movement stop at the original end.
            val padding = ByteArray((track.bufferSizeInFrames * 2 - bytes.size).coerceAtLeast(0))
            var written = 0
            var padded = 0
            track.play()
            withTimeoutOrNull(5000L + pcm.limit() / 16) {
                while (isActive) {
                    if (written < bytes.size) {
                        val result = track.write(bytes, written, minOf(2048, bytes.size - written),
                            AudioTrack.WRITE_NON_BLOCKING)
                        check(result >= 0)
                        written += result
                    } else if (padded < padding.size) {
                        val result = track.write(padding, padded, padding.size - padded, AudioTrack.WRITE_NON_BLOCKING)
                        check(result >= 0)
                        padded += result
                    }
                    val position = track.playbackHeadPosition
                    if (position >= pcm.limit()) break
                    if (position > 0) {
                        val shape = articulation(pcm, position)
                        status.value = VoiceState(VoicePhase.Speaking, shape.amplitude, part, shape.spread,
                            playbackOnly = status.value.playbackOnly)
                    }
                    delay(16)
                }
            } ?: throw ReplyFailure("Playback stalled. Tap Talk to resume.")
        } finally {
            if (speaker === track) {
                speaker = null
                ducked = false
            }
            track.release()
        }
    }
}
