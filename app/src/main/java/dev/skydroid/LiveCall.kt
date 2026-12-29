package dev.skydroid

import android.content.Context
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.*
import org.json.JSONObject
import org.webrtc.*
import org.webrtc.audio.JavaAudioDeviceModule
import java.net.URL
import java.nio.ByteBuffer
import javax.net.ssl.HttpsURLConnection

/** The controller supplies frames only from an active Android projection. */
internal interface LiveController {
    suspend fun frame(): JavaI420Buffer?
    fun event(value: JSONObject, send: (JSONObject) -> Boolean)
}

/** Direct WebRTC negotiation with OpenAI. Live access is separate from sign-in. */
internal class LiveCall(
    private val context: Context,
    private val status: (String) -> Unit,
    private val transcript: (String) -> Unit,
    private val failed: (String) -> Unit,
    private val broker: LiveBroker = HttpsLiveBroker(context.applicationContext),
    private val controller: LiveController? = null,
) {
    private val withVideo get() = controller != null
    private val ui = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val gathered = CompletableDeferred<Unit>()
    private val ready = CompletableDeferred<Unit>()
    private val captions = LiveProtocol.Captions()
    private var pc: PeerConnection? = null
    private var channel: DataChannel? = null
    private var adm: JavaAudioDeviceModule? = null
    private var factory: PeerConnectionFactory? = null
    private var egl: EglBase? = null
    private var audio: AudioSource? = null
    private var mic: AudioTrack? = null
    private var video: VideoSource? = null
    private var screen: VideoTrack? = null
    @Volatile private var ending = false
    private var disposed = false
    private var subscribed = false

    fun start() {
        scope.launch {
            try {
                withTimeout(38_000) {
                    val peer = setup()
                    val local = Sdp()
                    peer.createOffer(local, MediaConstraints())
                    val desc = local.created.await()
                    val set = Sdp()
                    peer.setLocalDescription(set, desc)
                    set.applied.await()
                    withTimeoutOrNull(2000) { gathered.await() }
                    val offer = peer.localDescription.description
                    if (withVideo && !LiveProtocol.validSdp(offer, true))
                        throw LiveProblem("This phone can’t stream the H.264 video GPT-Live needs.")
                    val answer = withContext(Dispatchers.IO) {
                        val session = context.resources.openRawResource(R.raw.session)
                            .bufferedReader().use { it.readText() }
                        val payload = LiveProtocol.offer(offer, withVideo, session)
                        LiveProtocol.answer(broker.exchange(payload), withVideo)
                    }
                    val remote = Sdp()
                    peer.setRemoteDescription(remote, SessionDescription(SessionDescription.Type.ANSWER, answer))
                    remote.applied.await()
                    ready.await()
                }
                ensureActive()
                pc?.setAudioRecording(true)
                mic?.setEnabled(true)
                status(if (withVideo) "Live with screen" else "Live conversation")
                if (withVideo) stream()
            } catch (_: TimeoutCancellationException) {
                fail("Live connection timed out. Check your connection and try again.")
            } catch (e: CancellationException) { throw e }
            catch (e: LiveProblem) { fail(e.userText) }
            catch (e: OpenAiHttp.Failure) { fail(e.message ?: "Please sign in again.") }
            catch (_: Exception) { fail("Couldn’t connect to GPT-Live. Check your connection and try again.") }
            catch (_: LinkageError) { fail("WebRTC isn’t available on this phone.") }
        }
    }

    private fun setup(): PeerConnection {
        initialize(context)
        val sound = JavaAudioDeviceModule.builder(context)
            .setUseHardwareAcousticEchoCanceler(true).setUseHardwareNoiseSuppressor(true)
            .createAudioDeviceModule().also { adm = it }
        val builder = PeerConnectionFactory.builder().setAudioDeviceModule(sound)
        if (withVideo) {
            val base = EglBase.create().also { egl = it }
            builder.setVideoEncoderFactory(DefaultVideoEncoderFactory(base.eglBaseContext, true, true))
                .setVideoDecoderFactory(DefaultVideoDecoderFactory(base.eglBaseContext))
        }
        val f = builder.createPeerConnectionFactory().also { factory = it }
        val config = PeerConnection.RTCConfiguration(emptyList()).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
        }
        val peer = checkNotNull(f.createPeerConnection(config, observer)).also { pc = it }
        peer.setAudioRecording(false)
        val src = f.createAudioSource(MediaConstraints()).also { audio = it }
        val track = f.createAudioTrack("voice", src).also { mic = it; it.setEnabled(false) }
        peer.addTrack(track, listOf("skydroid"))
        if (withVideo) {
            val source = f.createVideoSource(true).also { video = it }
            val videoTrack = f.createVideoTrack("screen", source).also { screen = it; it.setEnabled(false) }
            checkNotNull(peer.addTransceiver(videoTrack,
                RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_ONLY)))
        }
        val events = checkNotNull(peer.createDataChannel("oai-events", DataChannel.Init()))
        channel = events
        events.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previous: Long) {}
            override fun onStateChange() {
                if (events.state() == DataChannel.State.CLOSED) ui.post {
                    if (ending) release() else fail("The live connection ended.")
                }
            }
            override fun onMessage(message: DataChannel.Buffer) {
                if (message.binary || message.data.remaining() > 96 * 1024) return
                val event = runCatching {
                    JSONObject(Charsets.UTF_8.decode(message.data).toString())
                }.getOrNull() ?: return
                ui.post { onEvent(event) }
            }
        })
        return peer
    }

    private val observer = object : PeerConnection.Observer {
        override fun onSignalingChange(s: PeerConnection.SignalingState) {}
        override fun onIceConnectionChange(s: PeerConnection.IceConnectionState) {}
        override fun onIceConnectionReceivingChange(b: Boolean) {}
        override fun onIceGatheringChange(s: PeerConnection.IceGatheringState) {
            if (s == PeerConnection.IceGatheringState.COMPLETE) gathered.complete(Unit)
        }
        override fun onIceCandidate(c: IceCandidate) {}
        override fun onIceCandidatesRemoved(c: Array<out IceCandidate>) {}
        override fun onAddStream(s: MediaStream) {}
        override fun onRemoveStream(s: MediaStream) {}
        override fun onDataChannel(dc: DataChannel) {}
        override fun onRenegotiationNeeded() {}
        override fun onConnectionChange(s: PeerConnection.PeerConnectionState) {
            if (s == PeerConnection.PeerConnectionState.FAILED) ui.post { fail("The live connection failed.") }
        }
    }

    private class Sdp : SdpObserver {
        val created = CompletableDeferred<SessionDescription>()
        val applied = CompletableDeferred<Unit>()
        override fun onCreateSuccess(s: SessionDescription) { created.complete(s) }
        override fun onSetSuccess() { applied.complete(Unit) }
        override fun onCreateFailure(e: String) { created.completeExceptionally(IllegalStateException()) }
        override fun onSetFailure(e: String) { applied.completeExceptionally(IllegalStateException()) }
    }

    private fun onEvent(event: JSONObject) {
        if (disposed) return
        if (event.optString("type") == "session.closed") {
            if (!ending) fail("Live conversation ended.")
            release()
            return
        }
        if (ending) return
        when (event.optString("type")) {
            "session.started" -> ready.complete(Unit)
            "error", "session.error" -> fail("GPT-Live couldn’t continue. Check your API project.")
            else -> {
                if (controller != null && ready.isCompleted) controller.event(event) { response ->
                    val data = response.toString().toByteArray()
                    val dc = channel
                    !ending && data.size <= 48 * 1024 && dc != null &&
                        dc.state() == DataChannel.State.OPEN && dc.send(DataChannel.Buffer(ByteBuffer.wrap(data), false))
                }
                else captions.add(event)?.let(transcript)
            }
        }
    }

    private suspend fun stream() {
        val capture = checkNotNull(video).capturerObserver
        capture.onCapturerStarted(true)
        subscribed = true
        screen?.setEnabled(true)
        while (!ending) {
            // Convert off the UI thread. Never leave an unowned native buffer on cancellation.
            withContext(Dispatchers.Default) {
                val buffer = controller?.frame() ?: return@withContext
                val frame = VideoFrame(buffer, 0, System.nanoTime())
                try { synchronized(capture) { if (!ending) capture.onFrameCaptured(frame) } }
                finally { frame.release() }
            }
            delay(if (controller == null) 170L else 140L)
        }
    }

    private fun fail(message: String) {
        if (!ending) failed(message)
    }

    fun close() {
        if (ending) return
        ending = true
        scope.cancel()
        broker.cancel()
        mic?.setEnabled(false)
        screen?.setEnabled(false)
        pc?.setAudioRecording(false)
        pc?.setAudioPlayout(false)
        val dc = channel
        if (dc != null && ready.isCompleted && dc.state() == DataChannel.State.OPEN) {
            val close = JSONObject().put("type", "session.close").toString().toByteArray()
            if (dc.send(DataChannel.Buffer(ByteBuffer.wrap(close), false))) {
                ui.postDelayed({ release() }, 2000)
                return
            }
        }
        release()
    }

    private fun release() {
        if (disposed) return
        disposed = true
        channel?.unregisterObserver()
        channel?.close()
        channel?.dispose()
        pc?.close()
        pc?.dispose()
        mic?.dispose()
        audio?.dispose()
        screen?.dispose()
        video?.let { source ->
            val capture = source.capturerObserver
            synchronized(capture) {
                if (subscribed) capture.onCapturerStopped()
                source.dispose()
            }
        }
        factory?.dispose()
        adm?.release()
        egl?.release()
    }

    companion object {
        private var initialized = false
        @Synchronized private fun initialize(context: Context) {
            if (!initialized) {
                PeerConnectionFactory.initialize(
                    PeerConnectionFactory.InitializationOptions.builder(context).createInitializationOptions())
                initialized = true
            }
        }
    }
}

internal fun interface LiveBroker {
    fun exchange(payload: String): String
    fun cancel() {}
}

private class LiveProblem(val userText: String) : Exception()

private class HttpsLiveBroker(private val context: Context) : LiveBroker {
    @Volatile private var request: HttpsURLConnection? = null
    @Volatile private var ending = false

    override fun cancel() {
        ending = true
        request?.let { connection -> Thread { runCatching { connection.disconnect() } }.start() }
    }

    override fun exchange(payload: String): String {
        val token = ChatAccount(context).token(OpenAiHttp())
        val connection = URL(OpenAiHttp.RESOURCE + "/live/sessions").openConnection() as HttpsURLConnection
        request = connection
        try {
            if (ending) throw CancellationException()
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 8000
            connection.readTimeout = 17000
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("Authorization", "Bearer $token")
            val data = payload.toByteArray()
            connection.setFixedLengthStreamingMode(data.size)
            connection.outputStream.use { it.write(data) }
            when (connection.responseCode) {
                200, 201 -> Unit
                401, 403 -> throw LiveProblem("OpenAI didn’t grant live access for this ChatGPT account.")
                429 -> throw LiveProblem("Live session limit reached. Try again later.")
                else -> throw LiveProblem("OpenAI couldn’t start a live session for this account.")
            }
            val raw = connection.inputStream.bufferedReader().use { input ->
                val out = StringBuilder()
                val buf = CharArray(4096)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    require(out.length + n <= 131072)
                    out.append(buf, 0, n)
                }
                out.toString()
            }
            return raw
        } finally { request = null; connection.disconnect() }
    }
}
