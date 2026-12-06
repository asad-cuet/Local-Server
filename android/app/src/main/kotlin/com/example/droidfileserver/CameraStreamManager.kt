package com.example.droidfileserver

import android.Manifest
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import org.json.JSONArray
import org.json.JSONObject
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.JavaI420Buffer
import org.webrtc.MediaConstraints
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.VideoFrame
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import java.lang.ref.WeakReference
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal class CameraStreamManager(private val activity: MainActivity) {
    private val lock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val analyzerExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val observers = CopyOnWriteArraySet<(Map<String, Any?>) -> Unit>()

    @Volatile
    private var appVisible = false

    @Volatile
    private var armed = false

    @Volatile
    private var state = "idle"

    @Volatile
    private var lastError: String? = null

    private var activeSession: StreamSession? = null
    private var eglBase: EglBase? = null
    private var peerConnectionFactory: PeerConnectionFactory? = null

    fun addObserver(observer: (Map<String, Any?>) -> Unit) {
        observers.add(observer)
    }

    fun removeObserver(observer: (Map<String, Any?>) -> Unit) {
        observers.remove(observer)
    }

    fun setAppVisible(visible: Boolean) {
        appVisible = visible
        if (!visible) {
            disarm()
        } else {
            publish()
        }
    }

    fun arm(): Map<String, Any?> {
        if (!appVisible) {
            throw CameraStreamException(409, "Keep the app open to enable Live Camera.")
        }
        if (!hasCameraPermission()) {
            throw CameraStreamException(403, "Camera permission is required to stream.")
        }
        synchronized(lock) {
            armed = true
            lastError = null
            state = "ready"
        }
        publish()
        return snapshot()
    }

    fun disarm(): Map<String, Any?> {
        armed = false
        stopSession()
        synchronized(lock) {
            state = if (appVisible) "idle" else "background"
            lastError = null
        }
        publish()
        return snapshot()
    }

    fun snapshot(): Map<String, Any?> {
        val session = synchronized(lock) { activeSession }
        return mapOf(
            "available" to appVisible,
            "armed" to armed,
            "permissionGranted" to hasCameraPermission(),
            "appVisible" to appVisible,
            "state" to state,
            "message" to lastError,
            "sessionId" to session?.id,
            "facing" to session?.facing,
            "quality" to session?.quality,
        )
    }

    fun createSession(offerSdp: String, facing: String, quality: String): JSONObject {
        if (offerSdp.isBlank() || offerSdp.length > MAX_SDP_LENGTH) {
            throw CameraStreamException(400, "A valid WebRTC offer is required.")
        }
        if (facing !in setOf("front", "rear")) {
            throw CameraStreamException(400, "Camera must be 'front' or 'rear'.")
        }
        if (quality !in QUALITY_SIZES.keys) {
            throw CameraStreamException(400, "Quality must be 480p, 720p, or 1080p.")
        }
        if (!appVisible || !armed) {
            throw CameraStreamException(
                409,
                "Open Live Camera in the Android app and enable it before starting a stream.",
            )
        }
        if (!hasCameraPermission()) {
            throw CameraStreamException(403, "Camera permission was denied. Allow it in Android settings.")
        }

        val session = StreamSession(UUID.randomUUID().toString(), facing, quality)
        synchronized(lock) {
            if (activeSession != null) {
                throw CameraStreamException(409, "A camera stream is already active.")
            }
            activeSession = session
            state = "starting"
            lastError = null
        }
        publish()

        try {
            val answer = negotiate(session, offerSdp)
            ensureCurrent(session)
            startCamera(session)
            ensureCurrent(session)
            synchronized(lock) {
                state = "connecting"
            }
            publish()
            return JSONObject()
                .put("sessionId", session.id)
                .put("sdp", answer)
                .put("type", "answer")
        } catch (error: Exception) {
            failSession(session, error.message ?: "Unable to start the camera stream.")
            if (error is CameraStreamException) throw error
            Log.e(TAG, "Unable to negotiate the camera stream", error)
            throw CameraStreamException(503, error.message ?: "Camera stream setup failed.")
        }
    }

    fun addRemoteCandidates(sessionId: String, candidates: JSONArray) {
        val session = requireSession(sessionId)
        if (candidates.length() > MAX_CANDIDATES_PER_REQUEST) {
            throw CameraStreamException(413, "Too many ICE candidates in one request.")
        }
        val parsed = ArrayList<IceCandidate>(candidates.length())
        for (index in 0 until candidates.length()) {
            val candidate = candidates.optJSONObject(index)
                ?: throw CameraStreamException(400, "An ICE candidate is invalid.")
            val sdp = candidate.optString("candidate", "")
            val mid = candidate.optString("sdpMid", "")
            val line = candidate.optInt("sdpMLineIndex", -1)
            if (sdp.isBlank() || sdp.length > MAX_CANDIDATE_LENGTH || line < 0) {
                throw CameraStreamException(400, "An ICE candidate is invalid.")
            }
            parsed.add(IceCandidate(mid.ifEmpty { null }, line, sdp))
        }
        synchronized(session.candidateLock) {
            if (session.remoteDescriptionSet) {
                parsed.forEach { session.peerConnection?.addIceCandidate(it) }
            } else {
                session.pendingRemoteCandidates.addAll(parsed)
            }
        }
    }

    fun localCandidates(sessionId: String, after: Int): JSONObject {
        val session = requireSession(sessionId)
        if (after < 0) throw CameraStreamException(400, "Candidate offset cannot be negative.")
        val candidates = JSONArray()
        val current = session.localCandidates
        for (index in after until minOf(current.size, after + MAX_CANDIDATES_PER_REQUEST)) {
            candidates.put(current[index])
        }
        return JSONObject()
            .put("candidates", candidates)
            .put("next", minOf(current.size, after + MAX_CANDIDATES_PER_REQUEST))
            .put("complete", session.peerConnection?.iceGatheringState() ==
                PeerConnection.IceGatheringState.COMPLETE)
    }

    fun stopSession(sessionId: String) {
        val session = requireSession(sessionId)
        synchronized(lock) {
            if (activeSession !== session) return
            activeSession = null
            session.cancelled.set(true)
            state = if (armed && appVisible) "ready" else "idle"
            lastError = null
        }
        releaseSession(session)
        publish()
    }

    fun close() {
        disarm()
        synchronized(lock) {
            peerConnectionFactory?.dispose()
            peerConnectionFactory = null
            eglBase?.release()
            eglBase = null
        }
        analyzerExecutor.shutdownNow()
    }

    private fun negotiate(session: StreamSession, offerSdp: String): String {
        val factory = getPeerConnectionFactory()
        val configuration = PeerConnection.RTCConfiguration(emptyList()).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
        }
        val observer = createPeerObserver(session)
        val peer = factory.createPeerConnection(configuration, observer)
            ?: throw CameraStreamException(503, "Unable to create the WebRTC connection.")
        session.peerConnection = peer

        val source = factory.createVideoSource(false)
        session.videoSource = source
        val track = factory.createVideoTrack("camera-track", source)
        session.videoTrack = track
        peer.addTrack(track, listOf("camera-stream"))

        awaitSdpOperation { callback ->
            peer.setRemoteDescription(
                callback,
                SessionDescription(SessionDescription.Type.OFFER, offerSdp),
            )
        }
        synchronized(session.candidateLock) {
            session.remoteDescriptionSet = true
            session.pendingRemoteCandidates.forEach { peer.addIceCandidate(it) }
            session.pendingRemoteCandidates.clear()
        }

        val answer = createAnswer(peer)
        awaitSdpOperation { callback -> peer.setLocalDescription(callback, answer) }
        return peer.localDescription?.description
            ?: throw CameraStreamException(503, "WebRTC did not produce an answer.")
    }

    private fun createAnswer(peer: PeerConnection): SessionDescription {
        val result = CompletableFuture<SessionDescription>()
        peer.createAnswer(object : SdpObserver {
            override fun onCreateSuccess(description: SessionDescription) {
                result.complete(description)
            }

            override fun onSetSuccess() = Unit

            override fun onCreateFailure(error: String) {
                result.completeExceptionally(IllegalStateException(error))
            }

            override fun onSetFailure(error: String) = Unit
        }, MediaConstraints())
        return result.get(SDP_TIMEOUT_SECONDS, TimeUnit.SECONDS)
    }

    private fun awaitSdpOperation(operation: (SdpObserver) -> Unit) {
        val result = CompletableFuture<Unit>()
        operation(object : SdpObserver {
            override fun onCreateSuccess(description: SessionDescription) = Unit

            override fun onSetSuccess() {
                result.complete(Unit)
            }

            override fun onCreateFailure(error: String) {
                result.completeExceptionally(IllegalStateException(error))
            }

            override fun onSetFailure(error: String) {
                result.completeExceptionally(IllegalStateException(error))
            }
        })
        result.get(SDP_TIMEOUT_SECONDS, TimeUnit.SECONDS)
    }

    private fun startCamera(session: StreamSession) {
        ensureCurrent(session)
        val provider = ProcessCameraProvider.getInstance(activity)
            .get(CAMERA_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        val targetSize = QUALITY_SIZES.getValue(session.quality)
        val aspectStrategy = if (session.quality == "480p") {
            AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
        } else {
            AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY
        }
        val analysis = ImageAnalysis.Builder()
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setAspectRatioStrategy(aspectStrategy)
                    .setResolutionStrategy(
                        ResolutionStrategy(
                            targetSize,
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER,
                        ),
                    )
                    .build(),
            )
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()
        session.analysis = analysis

        val selector = CameraSelector.Builder()
            .requireLensFacing(
                if (session.facing == "front") {
                    CameraSelector.LENS_FACING_FRONT
                } else {
                    CameraSelector.LENS_FACING_BACK
                },
            )
            .build()
        val bound = CompletableFuture<Unit>()
        mainHandler.post {
            try {
                ensureCurrent(session)
                if (!activity.lifecycle.currentState.isAtLeast(
                        androidx.lifecycle.Lifecycle.State.RESUMED,
                    )
                ) {
                    throw CameraStreamException(409, "Keep the app visible while streaming.")
                }
                if (!provider.hasCamera(selector)) {
                    throw CameraStreamException(
                        503,
                        "The selected ${session.facing} camera is unavailable.",
                    )
                }
                session.provider = provider
                val camera = provider.bindToLifecycle(activity, selector, analysis)
                session.videoSource?.capturerObserver?.onCapturerStarted(true)
                session.capturerStarted.set(true)
                analysis.setAnalyzer(analyzerExecutor) { image -> sendFrame(session, image) }
                val observer = Observer<CameraState> { cameraState ->
                    val cameraError = cameraState.error ?: return@Observer
                    failSession(
                        session,
                        "Camera error (${cameraError.code}). Stop and try again.",
                    )
                }
                session.cameraStateObserver = observer
                session.cameraState = camera.cameraInfo.cameraState
                camera.cameraInfo.cameraState.observe(activity, observer)
                bound.complete(Unit)
            } catch (error: Exception) {
                bound.completeExceptionally(error)
            }
        }
        bound.get(CAMERA_TIMEOUT_SECONDS, TimeUnit.SECONDS)
    }

    private fun sendFrame(session: StreamSession, image: ImageProxy) {
        try {
            if (session.cancelled.get() || activeSession !== session) return
            val frameImage = image.image ?: return
            val width = image.width
            val height = image.height
            val buffer = JavaI420Buffer.allocate(width, height)
            var frame: VideoFrame? = null
            try {
                copyPlane(frameImage.planes[0], width, height, buffer.dataY, buffer.strideY)
                copyPlane(
                    frameImage.planes[1],
                    (width + 1) / 2,
                    (height + 1) / 2,
                    buffer.dataU,
                    buffer.strideU,
                )
                copyPlane(
                    frameImage.planes[2],
                    (width + 1) / 2,
                    (height + 1) / 2,
                    buffer.dataV,
                    buffer.strideV,
                )
                frame = VideoFrame(buffer, image.imageInfo.rotationDegrees, frameImage.timestamp)
                session.videoSource?.capturerObserver?.onFrameCaptured(frame)
            } catch (error: Exception) {
                throw error
            } finally {
                if (frame == null) buffer.release() else frame.release()
            }
        } catch (error: Exception) {
            if (!session.cancelled.get()) {
                Log.e(TAG, "Unable to convert a CameraX frame to WebRTC I420", error)
                failSession(session, "Camera frame conversion failed.")
            }
        } finally {
            image.close()
        }
    }

    private fun copyPlane(
        plane: android.media.Image.Plane,
        width: Int,
        height: Int,
        destination: ByteBuffer,
        destinationStride: Int,
    ) {
        val source = plane.buffer
        val sourceStart = source.position()
        for (row in 0 until height) {
            val destinationRow = row * destinationStride
            val sourceRow = sourceStart + row * plane.rowStride
            for (column in 0 until width) {
                destination.put(
                    destinationRow + column,
                    source.get(sourceRow + column * plane.pixelStride),
                )
            }
        }
    }

    private fun createPeerObserver(session: StreamSession): PeerConnection.Observer =
        object : PeerConnection.Observer {
            override fun onSignalingChange(state: PeerConnection.SignalingState) = Unit

            override fun onIceConnectionChange(iceState: PeerConnection.IceConnectionState) {
                if (session.cancelled.get()) return
                when (iceState) {
                    PeerConnection.IceConnectionState.CONNECTED,
                    PeerConnection.IceConnectionState.COMPLETED -> {
                        updateSessionState(session, "streaming", null)
                    }
                    PeerConnection.IceConnectionState.DISCONNECTED -> {
                        updateSessionState(session, "reconnecting", null)
                    }
                    PeerConnection.IceConnectionState.FAILED -> {
                        failSession(session, "WebRTC connection failed. Restart the stream.")
                    }
                    else -> Unit
                }
            }

            override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit

            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) = Unit

            override fun onIceCandidate(candidate: IceCandidate) {
                session.localCandidates.add(
                    JSONObject()
                        .put("candidate", candidate.sdp)
                        .put("sdpMid", candidate.sdpMid)
                        .put("sdpMLineIndex", candidate.sdpMLineIndex),
                )
            }

            override fun onIceCandidatesRemoved(candidates: Array<IceCandidate>) = Unit

            override fun onAddStream(stream: org.webrtc.MediaStream) = Unit

            override fun onRemoveStream(stream: org.webrtc.MediaStream) = Unit

            override fun onDataChannel(channel: org.webrtc.DataChannel) = Unit

            override fun onRenegotiationNeeded() = Unit

            override fun onAddTrack(receiver: org.webrtc.RtpReceiver, streams: Array<org.webrtc.MediaStream>) = Unit
        }

    private fun updateSessionState(session: StreamSession, nextState: String, message: String?) {
        synchronized(lock) {
            if (activeSession !== session) return
            state = nextState
            lastError = message
        }
        publish()
    }

    private fun failSession(session: StreamSession, message: String) {
        synchronized(lock) {
            if (activeSession !== session) return
            activeSession = null
            session.cancelled.set(true)
            state = "error"
            lastError = message
        }
        releaseSession(session)
        publish()
    }

    private fun stopSession() {
        val session = synchronized(lock) {
            val current = activeSession
            activeSession = null
            current?.cancelled?.set(true)
            current
        }
        session?.let(::releaseSession)
    }

    private fun releaseSession(session: StreamSession) {
        val releaseCamera = {
            session.analysis?.clearAnalyzer()
            session.provider?.let { provider ->
                session.analysis?.let(provider::unbind)
            }
            session.cameraStateObserver?.let { observer ->
                session.cameraState?.removeObserver(observer)
            }
            session.cameraStateObserver = null
            session.cameraState = null
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            releaseCamera()
        } else {
            val released = java.util.concurrent.CountDownLatch(1)
            mainHandler.post {
                try {
                    releaseCamera()
                } finally {
                    released.countDown()
                }
            }
            try {
                if (!released.await(CAMERA_RELEASE_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                    Log.w(TAG, "Timed out while releasing the CameraX use case")
                }
            } catch (error: InterruptedException) {
                Thread.currentThread().interrupt()
                Log.w(TAG, "Interrupted while releasing the CameraX use case", error)
            }
        }
        if (session.capturerStarted.compareAndSet(true, false)) {
            session.videoSource?.capturerObserver?.onCapturerStopped()
        }
        session.peerConnection?.close()
        session.peerConnection?.dispose()
        session.videoTrack?.dispose()
        session.videoSource?.dispose()
    }

    private fun requireSession(sessionId: String): StreamSession =
        synchronized(lock) {
            activeSession?.takeIf { it.id == sessionId }
        } ?: throw CameraStreamException(404, "Camera session not found.")

    private fun ensureCurrent(session: StreamSession) {
        if (session.cancelled.get() || !appVisible || !armed) {
            throw CameraStreamException(409, "Camera streaming is no longer enabled.")
        }
    }

    private fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(activity, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED

    private fun getPeerConnectionFactory(): PeerConnectionFactory {
        synchronized(lock) {
            peerConnectionFactory?.let { return it }
            if (!factoryInitialized) {
                synchronized(FACTORY_LOCK) {
                    if (!factoryInitialized) {
                        PeerConnectionFactory.initialize(
                            PeerConnectionFactory.InitializationOptions.builder(activity)
                                .createInitializationOptions(),
                        )
                        factoryInitialized = true
                    }
                }
            }
            val egl = EglBase.create()
            eglBase = egl
            return PeerConnectionFactory.builder()
                .setVideoEncoderFactory(
                    DefaultVideoEncoderFactory(egl.eglBaseContext, true, true),
                )
                .createPeerConnectionFactory()
                .also { peerConnectionFactory = it }
        }
    }

    private fun publish() {
        val value = snapshot()
        observers.forEach { observer ->
            try {
                observer(value)
            } catch (error: RuntimeException) {
                Log.w(TAG, "A camera status observer failed", error)
            }
        }
    }

    private data class StreamSession(
        val id: String,
        val facing: String,
        val quality: String,
        val cancelled: AtomicBoolean = AtomicBoolean(false),
        val capturerStarted: AtomicBoolean = AtomicBoolean(false),
        val candidateLock: Any = Any(),
        val localCandidates: MutableList<JSONObject> =
            java.util.concurrent.CopyOnWriteArrayList(),
        val pendingRemoteCandidates: MutableList<IceCandidate> = ArrayList(),
    ) {
        @Volatile var peerConnection: PeerConnection? = null
        @Volatile var videoSource: VideoSource? = null
        @Volatile var videoTrack: VideoTrack? = null
        @Volatile var analysis: ImageAnalysis? = null
        @Volatile var provider: ProcessCameraProvider? = null
        @Volatile var cameraStateObserver: Observer<CameraState>? = null
        @Volatile var cameraState: LiveData<CameraState>? = null
        @Volatile var remoteDescriptionSet = false
    }

    companion object {
        private const val TAG = "DroidFileCamera"
        private const val MAX_SDP_LENGTH = 256 * 1024
        private const val MAX_CANDIDATE_LENGTH = 2_048
        private const val MAX_CANDIDATES_PER_REQUEST = 64
        private const val SDP_TIMEOUT_SECONDS = 12L
        private const val CAMERA_TIMEOUT_SECONDS = 12L
        private const val CAMERA_RELEASE_TIMEOUT_SECONDS = 3L
        private val FACTORY_LOCK = Any()
        @Volatile private var factoryInitialized = false
        private val QUALITY_SIZES = mapOf(
            "480p" to android.util.Size(640, 480),
            "720p" to android.util.Size(1280, 720),
            "1080p" to android.util.Size(1920, 1080),
        )
    }
}

internal class CameraStreamException(
    val statusCode: Int,
    override val message: String,
) : Exception(message)

internal object CameraStreamRuntime {
    @Volatile
    private var managerRef: WeakReference<CameraStreamManager>? = null

    fun attach(manager: CameraStreamManager) {
        managerRef = WeakReference(manager)
    }

    fun detach(manager: CameraStreamManager) {
        if (managerRef?.get() === manager) managerRef = null
    }

    fun manager(): CameraStreamManager? = managerRef?.get()
}
