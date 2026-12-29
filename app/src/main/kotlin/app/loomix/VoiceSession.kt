package app.loomix

import android.annotation.SuppressLint
import android.content.Context
import android.media.*
import android.media.audiofx.AcousticEchoCanceler
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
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

// Content-free session markers. Playback-head values are track positions, not audible stop times.
internal data class VoiceTiming(
    val session: Long,
    val generation: Long,
    val turn: Long = 0,
    val interruptedGeneration: Long? = null,
    val speechDetectedNs: Long? = null,
    val utteranceFinalizedNs: Long? = null,
    val firstPlaybackProgressNs: Long? = null,
    val stopRequestedNs: Long? = null,
    val queueInvalidatedNs: Long? = null,
    val playbackHeadStoppedNs: Long? = null,
    val playbackHeadFrames: Int? = null,
    val listeningResumedNs: Long? = null,
    val transcribeNs: Long? = null,
    val synthesizeNs: Long? = null,
) {
    fun summary(): String {
        fun stamp(value: Long?) = value?.toString() ?: "na"
        fun frames(value: Int?) = value?.toString() ?: "na"
        fun id(value: Long?) = value?.toString() ?: "na"
        fun ms(value: Long?) = if (value == null) "na" else String.format(Locale.US, "%.2fms", value / 1_000_000.0)
        return buildString {
            append("session=").append(session)
            append(" turn=").append(turn)
            append(" generation=").append(generation)
            append(" interrupted_generation=").append(id(interruptedGeneration))
            append(" speech_detected_ns=").append(stamp(speechDetectedNs))
            append(" utterance_finalized_ns=").append(stamp(utteranceFinalizedNs))
            append(" first_playback_progress_ns=").append(stamp(firstPlaybackProgressNs))
            append(" stop_requested_ns=").append(stamp(stopRequestedNs))
            append(" queue_invalidated_ns=").append(stamp(queueInvalidatedNs))
            append(" playback_head_stopped_ns=").append(stamp(playbackHeadStoppedNs))
            append(" playback_head_frames=").append(frames(playbackHeadFrames))
            append(" listening_resumed_ns=").append(stamp(listeningResumedNs))
            append(" transcribe=").append(ms(transcribeNs))
            append(" synthesize=").append(ms(synthesizeNs))
        }
    }
}

private fun logVoiceTiming(timing: VoiceTiming) {
    Log.d("VoiceSession", timing.summary())
}

// Serializes track ownership so a stop cannot land between assignment and play().
internal class PlaybackOwnership {
    private val lock = Any()
    private var owner: Any? = null

    fun attach(current: () -> Boolean, track: Any, start: () -> Unit, abort: () -> Unit): Boolean {
        synchronized(lock) {
            if (!current()) {
                abort()
                return false
            }
            owner = track
            try {
                start()
            } catch (failure: Exception) {
                owner = null
                abort()
                throw failure
            }
            if (!current() || owner !== track) {
                abort()
                if (owner === track) owner = null
                return false
            }
            return true
        }
    }

    fun owns(track: Any) = synchronized(lock) { owner === track }

    fun stop(halt: (Any) -> Unit): Any? {
        synchronized(lock) {
            val track = owner
            if (track != null) halt(track)
            owner = null
            return track
        }
    }

    fun detach(track: Any) {
        synchronized(lock) {
            if (owner === track) owner = null
        }
    }
}

class VoiceSession internal constructor(
    private val scope: CoroutineScope,
    private val chat: Conversation,
    private val clock: () -> Long = System::nanoTime,
    private val debug: () -> Boolean = { chat.access?.debug == true },
    private val record: (VoiceTiming) -> Unit = ::logVoiceTiming,
) {
    private val status = MutableStateFlow(VoiceState())
    val state = status.asStateFlow()
    private var audio: Job? = null
    private var turnJob: Job? = null
    private var speaker: AudioTrack? = null
    private var ducked = false
    private var session = 0L
    private var generation = 0L
    private var turnId = 0L
    private var muted = false
    private var ending = false
    private val playback = PlaybackOwnership()
    private val detector = TurnDetector(clock)
    private var marks = VoiceTiming(0, 0)
    internal var lastTiming: VoiceTiming? = null
        private set
    private val timingHistory = ArrayDeque<VoiceTiming>()
    internal val recentTimings: List<VoiceTiming> get() = timingHistory.toList()
    private val attributes by lazy {
        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    }

    private fun phase(value: VoicePhase) { status.value = VoiceState(value) }

    private fun publish() {
        val snapshot = marks.copy(session = session, generation = generation, turn = marks.turn)
        lastTiming = snapshot
        val previous = timingHistory.lastOrNull()
        if (previous == null || previous.session != snapshot.session || previous.turn != snapshot.turn ||
            previous.generation != snapshot.generation || previous.interruptedGeneration != snapshot.interruptedGeneration
        ) {
            timingHistory.addLast(snapshot)
            while (timingHistory.size > 24) timingHistory.removeFirst()
        } else {
            timingHistory[timingHistory.lastIndex] = snapshot
        }
        if (debug()) record(snapshot)
    }

    private fun mark(update: VoiceTiming.() -> VoiceTiming) {
        marks = marks.update()
        publish()
    }

    private fun markIfCurrent(id: Long, update: VoiceTiming.() -> VoiceTiming) {
        if (id != generation) return
        mark(update)
    }

    fun interrupt() {
        if (state.value.playbackOnly) end() else cancelTurn()
    }

    private fun cancelTurn() {
        val interrupted = generation
        marks = marks.copy(
            interruptedGeneration = interrupted,
            stopRequestedNs = clock(),
            queueInvalidatedNs = null,
            playbackHeadStoppedNs = null,
            playbackHeadFrames = null,
            listeningResumedNs = null,
            firstPlaybackProgressNs = marks.firstPlaybackProgressNs,
        )
        generation++
        marks = marks.copy(generation = generation, queueInvalidatedNs = clock())
        chat.clearToolActivity()
        // A cancellation on Main.immediate can release the track inline.
        // Silence and flush it while we still own it.
        var frames: Int? = null
        playback.stop { owned ->
            val track = owned as AudioTrack
            // Head position is the last queued frame, not an audible stop measurement.
            frames = runCatching { track.playbackHeadPosition }.getOrNull()
            runCatching { track.setVolume(0f) }
            runCatching {
                track.pause()
                track.flush()
            }
        }
        speaker = null
        marks = marks.copy(playbackHeadStoppedNs = clock(), playbackHeadFrames = frames)
        ducked = false
        turnJob?.cancel()
        turnJob = null
        if (state.value.active && !state.value.playbackOnly && !muted && !ending) {
            phase(VoicePhase.Listening)
            marks = marks.copy(listeningResumedNs = clock())
        }
        publish()
    }

    fun mute() {
        if (!state.value.active || state.value.playbackOnly) return
        muted = !muted
        interrupt()
        detector.reset()
        phase(if (muted) VoicePhase.Muted else VoicePhase.Listening)
        if (!muted) mark { copy(listeningResumedNs = clock()) }
    }

    private var failures = 0

    fun end(error: String? = null) {
        failures = 0
        ending = true
        cancelTurn()
        session++
        audio?.cancel()
        audio = null
        detector.reset()
        muted = false
        turnId = 0L
        phase(VoicePhase.Off)
        ending = false
        if (error != null) chat.voiceError(error)
    }

    internal fun noteRouteChange() {
        if (state.value.active) end("Audio route changed. Tap Talk to resume.")
    }

    internal fun noteFocusLost() {
        if (state.value.active) end("Audio focus changed. Tap Talk to resume.")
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
        marks = VoiceTiming(activeSession, generation)
        turnId = 0L
        timingHistory.clear()
        status.value = VoiceState(VoicePhase.Starting, playbackOnly = playbackOnly)
        audio = scope.launch {
            val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(attributes)
                .setOnAudioFocusChangeListener { if (session == activeSession && it < 0) noteFocusLost() }
                .build()
            val routes = object : AudioDeviceCallback() {
                private var initial = true
                override fun onAudioDevicesAdded(devices: Array<out AudioDeviceInfo>) {
                    if (session == activeSession && !initial) noteRouteChange()
                    initial = false
                }
                override fun onAudioDevicesRemoved(devices: Array<out AudioDeviceInfo>) {
                    if (session == activeSession) noteRouteChange()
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
                    mark { copy(speechDetectedNs = detector.lastDetectionNs ?: clock()) }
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
        turnId++
        marks = VoiceTiming(
            session,
            id,
            turn = turnId,
            speechDetectedNs = marks.speechDetectedNs,
            utteranceFinalizedNs = clock(),
        )
        publish()
        phase(VoicePhase.Finalizing)
        turnJob = scope.launch {
            try {
                val (text, elapsed) = measureSpeech(clock) { speech.transcribe(clip) }
                markIfCurrent(id) { copy(transcribeNs = elapsed) }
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
                failures = 0
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (id == generation) {
                    val failure = e as? ReplyFailure
                    // One dropped request should not end a rehearsal. A second in a row, or a bad key, does.
                    if (failure?.fatal == true || ++failures >= 2) {
                        end(failure?.detail ?: "Voice unavailable. You can still type.")
                    } else chat.voiceError(failure?.detail ?: "Connection problem. Say that again.")
                }
            } finally {
                clip.fill(0)
                if (id == generation) {
                    chat.clearToolActivity()
                    phase(VoicePhase.Listening)
                    markIfCurrent(id) { copy(listeningResumedNs = clock()) }
                }
            }
        }
    }

    private suspend fun speak(
        part: String, speech: Speech, state: ConversationState, output: suspend (ByteArray, String) -> Unit,
    ) {
        currentCoroutineContext().ensureActive()
        status.value = VoiceState(VoicePhase.Preparing, caption = part, playbackOnly = status.value.playbackOnly)
        val spoken = if ((chat.generator as? Sarvam)?.dictId?.isNotBlank() == true) part else state.profile.spokenText(part)
        val lang = when {
            state.preferences.language != "auto" -> state.preferences.language
            else -> Tongue.fromText(spoken, speech.detectedLanguage()).code
        }
        val id = generation
        val (bytes, elapsed) = measureSpeech(clock) {
            try {
                speech.synthesize(spoken, lang, state.preferences.speed / 100.0)
            } catch (failure: java.io.IOException) {
                if ((failure as? ReplyFailure)?.fatal == true) throw failure
                // One quick retry covers a dropped segment without ending the rehearsal.
                kotlinx.coroutines.delay(400)
                speech.synthesize(spoken, lang, state.preferences.speed / 100.0)
            }
        }
        try {
            markIfCurrent(id) { copy(synthesizeNs = elapsed) }
            currentCoroutineContext().ensureActive()
            if (id != generation) return
            output(bytes, part)
            currentCoroutineContext().ensureActive()
        } finally {
            bytes.fill(0)
        }
    }

    private suspend fun play(bytes: ByteArray, part: String) {
        if (bytes.isEmpty() || bytes.size % 2 != 0) throw ReplyFailure("Invalid speech audio.")
        val playGeneration = generation
        val playSession = session
        fun current() = playGeneration == generation && playSession == session && scope.isActive
        currentCoroutineContext().ensureActive()
        val pcm = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val minimum = AudioTrack.getMinBufferSize(16000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val track = AudioTrack.Builder().setAudioAttributes(attributes)
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setSampleRate(16000).build())
            .setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(maxOf(minimum, 4096)).build()
        val started = playback.attach(
            current = { current() },
            track = track,
            start = {
                track.play()
                speaker = track
            },
            abort = {
                runCatching { track.pause() }
                runCatching { track.flush() }
                runCatching { track.release() }
            },
        )
        if (!started) return
        try {
            // Some routes wait for a full buffer, even when the whole clip is shorter.
            // Pad only the queue. Completion and facial movement stop at the original end.
            val padding = ByteArray((track.bufferSizeInFrames * 2 - bytes.size).coerceAtLeast(0))
            var written = 0
            var padded = 0
            withTimeoutOrNull(5000L + pcm.limit() / 16) {
                while (isActive && playback.owns(track) && current()) {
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
                    if (position > 0 && marks.firstPlaybackProgressNs == null) {
                        markIfCurrent(playGeneration) { copy(firstPlaybackProgressNs = clock()) }
                    }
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
            playback.detach(track)
            if (speaker === track) {
                speaker = null
                ducked = false
            }
            runCatching { track.release() }
        }
    }
}
