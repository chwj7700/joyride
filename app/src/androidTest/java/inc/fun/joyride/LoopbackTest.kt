package inc.`fun`.joyride.skydive

import android.graphics.Color
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.webrtc.*
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Synthetic pixels only. Exercises the packaged engine, codec and peer on the actual phone. */
class LoopbackTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val received = Channel<String>(8)
    @Test fun memoryUsesOnlyReceiptedOriginalText(): Unit = runBlocking {
        val output = Channel<String>(8)
        val memory = SessionMemory().apply { configure(true) }
        val activated = CompletableDeferred<Unit>()
        val accepted = CompletableDeferred<Unit>()
        val calls = SkydiveCalls(context, { output.trySend(it) }, { activated.complete(Unit) },
            { output.close(IllegalStateException("Session ended: $it")) }, accepted = { accepted.complete(Unit) },
            memory = memory) { _, _, _ -> fail("Unexpected device action") }
        suspend fun next() = JSONObject(withTimeout(8000) { output.receive() })
        fun accept(event: JSONObject) = calls.post("event", JSONObject()
            .put("type", "input.accepted").put("delivery", "inference_transport")
            .put("client_event_id", event.getString("event_id"))
            .put("submission_id", event.getString("submission_id")).toString())
        try {
            calls.post("start", JSONObject().put("id", "one").put("task", "서울 일정 확인"))
            calls.post("event", """{"type":"session.created","session":{"id":"one"}}""")
            val initial = next()
            assertTrue(memory.snapshot().excerpts.isEmpty())
            accept(initial)
            withTimeout(5000) { activated.await() }
            memory.configure(true, "조회만")
            calls.post("append", "내일도")
            val follow = next()
            val wire = follow.getString("text")
            assertTrue(wire.contains("조회만") && wire.contains("서울 일정 확인") && wire.endsWith("내일도"))
            assertEquals(listOf("서울 일정 확인"), memory.snapshot().excerpts)
            accept(follow)
            withTimeout(5000) { accepted.await() }
            assertEquals(listOf("서울 일정 확인", "내일도"), memory.snapshot().excerpts)
        } finally { calls.close() }
        assertTrue(memory.snapshot().excerpts.isEmpty())
    }
    @Test fun resumeProgressThroughEmbeddedEngine(): Unit = runBlocking {
        val slot = CheckpointSlot("joyride.test.resume")
        val goal = "서울 일정 확인"
        val resume = "내일 일정부터 이어서 확인"
        val output = Channel<String>(8)
        val active = Channel<Unit>(2)
        val interrupted = CompletableDeferred<Unit>()
        fun memory() = SessionMemory(write = { slot.save(context, it.encode("test-owner")) })
        fun engine(memory: SessionMemory) = SkydiveCalls(context, { output.trySend(it) },
            { active.trySend(Unit) }, { output.close(IllegalStateException("Session ended: $it")) },
            memory = memory) { method, _, ack ->
            // Simulate a disconnect after Back has been dispatched, before any result.
            if (method == "press_key") interrupted.complete(Unit)
            else ack(method == "type_text" || method == "skydive_label")
        }
        suspend fun next() = JSONObject(withTimeout(10000) { output.receive() })
        suspend fun SkydiveCalls.begin(id: String, text: String): JSONObject {
            post("start", JSONObject().put("id", id).put("task", text))
            post("event", """{"type":"session.created","session":{"id":"$id"}}""")
            return next().also { assertEquals("input.text.append", it.getString("type")) }
        }
        suspend fun SkydiveCalls.accept(event: JSONObject) {
            post("event", JSONObject().put("type", "input.accepted").put("delivery", "inference_transport")
                .put("client_event_id", event.getString("event_id"))
                .put("submission_id", event.getString("submission_id")).toString())
            withTimeout(5000) { active.receive() }
        }
        fun SkydiveCalls.command(seq: Int, stamp: Int, body: String) {
            post("event", """{"type":"computer.commands","batch_seq":$seq,"updates":[{"op":"ready",
                "command_id":"$seq","input_video_capture_ntp_ms":$stamp,"command":$body}]}""")
        }
        fun SkydiveCalls.frame(stamp: Int) {
            post("frame", JSONObject().put("frame_id", stamp).put("input_video_capture_ntp_ms", stamp)
                .put("width", 540).put("height", 1212).put("input_window", 1))
        }
        suspend fun status() = next().getJSONArray("results").getJSONObject(0).getString("status")
        try {
            slot.clear(context)
            val first = memory().apply { configure(true, persist = true) }
            engine(first).use { calls ->
                calls.accept(calls.begin("one", goal))
                calls.frame(1)
                calls.command(1, 1, """{"type":"computer.text","text":"PRIVATE EDIT"}""")
                assertEquals("succeeded", status())
                calls.command(2, 1, """{"type":"computer.scroll","dx":0,"dy":10}""")
                assertEquals("skipped", status())
                calls.frame(2)
                calls.command(3, 2, """{"type":"computer.label","text":"오늘 일정 확인 완료"}""")
                assertEquals("succeeded", status())
                calls.command(4, 2, """{"type":"computer.hotkey","name":"back"}""")
                withTimeout(5000) { interrupted.await() }
            }
            val saved = requireNotNull(TaskCheckpoint.decode(requireNotNull(slot.read(context)), "test-owner"))
            assertEquals("back", saved.pending?.action)
            val restored = memory()
            assertTrue(restored.restore(saved, automaticPrompt = false))
            engine(restored).use { calls ->
                val initial = calls.begin("two", resume)
                val wire = initial.getString("text")
                assertTrue(wire.contains(goal) && wire.endsWith(resume))
                assertTrue(wire.contains("text succeeded") && wire.contains("scroll skipped"))
                assertTrue(wire.contains("오늘 일정 확인 완료") && wire.contains("back unknown"))
                assertFalse(wire.contains("PRIVATE EDIT"))
                assertEquals(listOf(goal), restored.snapshot().excerpts)
                calls.accept(initial)
                assertEquals(listOf(goal, resume), restored.snapshot().excerpts)
                calls.post("append", "오후만")
                val follow = next().getString("text")
                assertTrue(follow.contains(resume) && follow.endsWith("오후만"))
                assertEquals(1, Regex("Current request:").findAll(follow).count())
            }
        } finally { slot.clear(context) }
    }
    @Test fun repeatTurnThroughEmbeddedEngine(): Unit = runBlocking {
        val output = Channel<String>(8)
        val activated = CompletableDeferred<Unit>()
        val calls = SkydiveCalls(context, { output.trySend(it) }, { activated.complete(Unit) },
            { output.close(IllegalStateException("Unexpected session end: $it")) },
            repeatAllowed = { it == 7L }) { _, _, _ -> fail("Unexpected device action") }
        suspend fun next() = JSONObject(withTimeout(12000) { output.receive() })
        fun accept(event: JSONObject) {
            calls.post("event", JSONObject().put("type", "input.accepted").put("delivery", "inference_transport")
                .put("client_event_id", event.getString("event_id"))
                .put("submission_id", event.opt("submission_id")).toString())
        }
        try {
            calls.post("start", JSONObject().put("id", "demo").put("task", "일정 확인").put("repeatId", 7))
            calls.post("event", """{"type":"session.created","session":{"id":"demo"}}""")
            val first = next()
            accept(first)
            withTimeout(5000) { activated.await() }
            calls.post("event", """{"type":"computer.commands","batch_seq":1,"updates":[{"op":"ready","command_id":"done","command":{"type":"computer.stop"}}]}""")
            val result = next()
            assertEquals("computer.command.results", result.getString("type"))
            accept(result)
            val repeated = next()
            assertEquals("일정 확인", repeated.getString("text"))
            assertNotEquals(first.getString("submission_id"), repeated.getString("submission_id"))
            accept(repeated)
            calls.post("event", """{"type":"computer.commands","batch_seq":2,"updates":[{"op":"ready","command_id":"again","command":{"type":"computer.stop"}}]}""")
            accept(next())
            calls.post("cancelRepeat")
            assertNull(withTimeoutOrNull(6000) { output.receive() })
        } finally { calls.close() }
    }
    private fun DataChannel.listen(open: CompletableDeferred<Unit>, receive: (String) -> Unit) {
        registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previous: Long) {}
            override fun onStateChange() { if (state() == DataChannel.State.OPEN) open.complete(Unit) }
            override fun onMessage(buffer: DataChannel.Buffer) = receive(Charsets.UTF_8.decode(buffer.data).toString())
        })
    }
    private fun DataChannel.text(value: String) {
        check(send(DataChannel.Buffer(ByteBuffer.wrap(value.toByteArray()), false)))
    }

    @Test fun startupErrorsCrossTheEmbeddedBridge(): Unit = runBlocking {
        checkStartupError("access_denied", SkydiveCalls.Outcome.ACCESS_DENIED)
        checkStartupError("rate_limit_exceeded", SkydiveCalls.Outcome.LIMITED)
        checkStartupError("input_size_limit_exceeded", SkydiveCalls.Outcome.FAILED)
    }

    private suspend fun checkStartupError(code: String, expected: SkydiveCalls.Outcome) {
        val outcome = CompletableDeferred<SkydiveCalls.Outcome>()
        val calls = SkydiveCalls(context, {}, { fail("Unexpected session") },
            { outcome.complete(it) }) { _, _, _ -> fail("Unexpected input") }
        try {
            calls.post("start", JSONObject().put("id", "test").put("task", ""))
            calls.post("event", """{"type":"error","error":{"code":"$code"}}""")
            assertEquals(expected, withTimeout(5000) { outcome.await() })
        } finally {
            calls.close()
        }
    }

    @Test fun webRtcAndCommands(): Unit = runBlocking {
        val started = SystemClock.elapsedRealtime()
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context).createInitializationOptions())
        val egl = EglBase.create()
        val stamp = CompletableDeferred<Long>()
        val decoded = CompletableDeferred<Unit>()
        val epoch = AtomicLong(7)
        val epochs = CaptureEpochs()
        val test = coroutineContext.job
        val sizes = Channel<Pair<Int, Int>>(Channel.CONFLATED)
        val pictures = Channel<Pair<Long,Long>>(Channel.CONFLATED)
        val rates = InstrumentationRegistry.getArguments().getString("motion")?.split(",")?.map { it.toInt() }.orEmpty()
        val probe = if (rates.isNotEmpty()) MotionProbe() else null
        val ready = CompletableDeferred<Unit>()
        val sent = Channel<String>(8)
        val calls = SkydiveCalls(context, { sent.trySend(it) }, { ready.complete(Unit) },
            { test.cancel(CancellationException("Protocol closed: $it")) }) { method, p, ack ->
            when (method) {
                "type_text", "skydive_label" -> received.trySend(p.getString("text"))
                "skydive_ink" -> received.trySend(if (p.optBoolean("clear")) "clear" else p.getJSONArray("xy").toString())
            }
            ack(true)
        }
        val encoder = SkydiveVideo(egl.eglBaseContext, epoch::get, { window, time, w, h ->
            calls.post("frame", JSONObject().put("frame_id", time).put("input_video_capture_ntp_ms", time)
                .put("width", w).put("height", h).put("input_window", window))
            pictures.trySend(window to time)
            stamp.complete(time)
        }, { test.cancel(CancellationException("Encoder failed")) }, epochs)
        assertTrue("No hardware encoder", encoder.supportedCodecs.isNotEmpty())
        val factory = PeerConnectionFactory.builder().setVideoEncoderFactory(encoder)
            .setVideoDecoderFactory(HardwareVideoDecoderFactory(egl.eglBaseContext)).createPeerConnectionFactory()
        val observer = PeerEvents()
        val receiver = object : PeerEvents() {
            override fun onTrack(transceiver: RtpTransceiver) {
                (transceiver.receiver.track() as? VideoTrack)?.addSink {
                    sizes.trySend(it.rotatedWidth to it.rotatedHeight)
                    if (!decoded.complete(Unit)) probe?.received(it)
                }
            }
        }
        val config = PeerConnection.RTCConfiguration(emptyList()).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
        }
        val a = factory.createPeerConnection(config, observer)!!
        val b = factory.createPeerConnection(config, receiver)!!
        listOf(a,b).forEach { it.setAudioPlayout(false); it.setAudioRecording(false) }
        val source = factory.createVideoSource(true)
        source.setVideoProcessor(EpochVideoProcessor(epochs, epoch::get))
        val track = factory.createVideoTrack("screen", source)
        a.addTransceiver(MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO,
            RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_ONLY))
        val sender = a.addTransceiver(track, RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_ONLY)).sender
        SkydiveVideo.configure(sender)
        val init = DataChannel.Init().apply { negotiated = true; id = 0 }
        val client = a.createDataChannel("", init)
        val server = b.createDataChannel("", init)
        val opened = CompletableDeferred<Unit>()
        val messages = Channel<String>(8)
        client.listen(CompletableDeferred()) { calls.post("event", it) }
        server.listen(opened) { messages.trySend(it) }
        try {
            withTimeout(15000L + rates.size * 12000L) {
                val offer = Description().also { a.createOffer(it, MediaConstraints()) }.await()!!
                Description().also { a.setLocalDescription(it, offer) }.await()
                observer.gathered.await()
                Description().also { b.setRemoteDescription(it, a.localDescription) }.await()
                val answer = Description().also { b.createAnswer(it, MediaConstraints()) }.await()!!
                Description().also { b.setLocalDescription(it, answer) }.await()
                receiver.gathered.await()
                calls.post("start", JSONObject().put("id","demo").put("task","type").put("ink",true))
                Description().also { a.setRemoteDescription(it, b.localDescription) }.await()
                opened.await()
                Log.i("Joyride", "Test channel open")
                server.text("""{"type":"session.created","session":{"id":"demo"}}""")
                client.text(sent.receive())
                val request = JSONObject(messages.receive())
                assertEquals("input.text.append", request.getString("type"))
                server.text(JSONObject().put("type","input.accepted").put("delivery","inference_transport")
                    .put("client_event_id",request.getString("event_id")).toString())
                ready.await()
                Log.i("Joyride", "Test typed handshake complete")
                source.capturerObserver.onCapturerStarted(true)
                val frames = launch {
                    while (isActive && !decoded.isCompleted) {
                        val frame = VideoFrame(JavaI420Buffer.allocate(540,1212),0,System.nanoTime())
                        source.capturerObserver.onFrameCaptured(frame)
                        frame.release()
                        delay(67)
                    }
                }
                val time = stamp.await()
                Log.i("Joyride", "Test encoded picture")
                decoded.await()
                frames.cancelAndJoin()
                val first = SystemClock.elapsedRealtime()
                server.text("""{"type":"computer.label.updated","label":"Hello","input_video_capture_ntp_ms":$time}""")
                assertEquals("Hello", received.receive())
                server.text("""{"type":"computer.commands","batch_seq":0,"updates":[{"op":"ready","command_id":"stroke","input_video_capture_ntp_ms":$time,"command":{"type":"computer.ink","tool":"pen","points":["12,123","18,200"],"size":4,"color":"blue"}},{"op":"ready","command_id":"clear","input_video_capture_ntp_ms":$time,"command":{"type":"computer.annotations.clear"}}]}""")
                assertEquals("[12,123,18,200]", received.receive())
                client.text(sent.receive())
                assertEquals("succeeded", JSONObject(messages.receive()).getJSONArray("results").getJSONObject(0).getString("status"))
                assertEquals("clear", received.receive())
                client.text(sent.receive())
                assertEquals("succeeded", JSONObject(messages.receive()).getJSONArray("results").getJSONObject(0).getString("status"))
                val command = """{"type":"computer.commands","batch_seq":1,"updates":[{"op":"ready","command_id":"1","input_video_capture_ntp_ms":$time,"command":{"type":"computer.text","text":"Café 🚀\nhello"}}]}"""
                server.text(command)
                assertEquals("Café 🚀\nhello", received.receive())
                client.text(sent.receive())
                val result = JSONObject(messages.receive()).getJSONArray("results").getJSONObject(0)
                assertEquals("succeeded", result.getString("status"))
                Log.i("Joyride", "Test first decode ${first-started} ms, command round trip ${SystemClock.elapsedRealtime()-first} ms")
                server.text(command.replace("\"1\"","\"2\"").replace("seq\":1", "seq\":2"))
                client.text(sent.receive())
                assertEquals("skipped", JSONObject(messages.receive()).getJSONArray("results").getJSONObject(0).getString("status"))
                if (probe == null) for ((w,h) in listOf(1212 to 540, 540 to 1212)) {
                    calls.post("interrupt")
                    val window = epoch.incrementAndGet()
                    source.adaptOutputFormat(w, h, SkydiveVideo.MAX_FPS)
                    val feed = launch {
                        while (isActive) {
                            val frame = VideoFrame(JavaI420Buffer.allocate(w,h), 0, System.nanoTime())
                            source.capturerObserver.onFrameCaptured(frame)
                            frame.release()
                            delay(67)
                        }
                    }
                    while (sizes.receive() != (w to h)) continue
                    feed.cancelAndJoin()
                    var picture = pictures.receive()
                    while (picture.first != window) picture = pictures.receive()
                    server.text("""{"type":"computer.label.updated","label":"Rotated","input_video_capture_ntp_ms":${picture.second}}""")
                    assertEquals("Rotated", received.receive())
                }
                probe?.run(egl.eglBaseContext, a, source, rates)
            }
        } finally {
            calls.close()
            client.unregisterObserver()
            server.unregisterObserver()
            client.dispose()
            server.dispose()
            a.dispose()
            b.dispose()
            source.capturerObserver.onCapturerStopped()
            source.setVideoProcessor(null)
            epochs.clear()
            track.dispose()
            source.dispose()
            factory.dispose()
            egl.release()
        }
    }

    @Test fun staticTextureKeepaliveRecoversAfterVoiceStopAndBlocksEpochJump(): Unit = runBlocking {
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(context).createInitializationOptions())
        val egl = EglBase.create()
        val epoch = AtomicLong(7)
        val test = coroutineContext.job
        val active = AtomicBoolean(true)
        val epochs = CaptureEpochs()
        val decodedCount = AtomicLong(0)
        val encodedWindows = ConcurrentLinkedQueue<Long>()
        val pictures = Channel<Pair<Long, Long>>(Channel.UNLIMITED)
        val ready = CompletableDeferred<Unit>()
        val sent = Channel<String>(16)
        val labels = Channel<String>(8)
        val calls = SkydiveCalls(context, { sent.trySend(it) }, { ready.complete(Unit) },
            { test.cancel(CancellationException("Protocol closed: $it")) }) { method, p, ack ->
            if (method == "type_text" || method == "skydive_label") labels.trySend(p.getString("text"))
            ack(true)
        }
        val encoder = SkydiveVideo(egl.eglBaseContext, epoch::get, { window, time, w, h ->
            encodedWindows.add(window)
            if (window == epoch.get() && window >= 0) {
                calls.post("frame", JSONObject().put("frame_id", time).put("input_video_capture_ntp_ms", time)
                    .put("width", w).put("height", h).put("input_window", window))
                pictures.trySend(window to time)
            }
        }, { test.cancel(CancellationException("Encoder failed")) }, epochs)
        assertTrue("No hardware encoder", encoder.supportedCodecs.isNotEmpty())
        val factory = PeerConnectionFactory.builder().setVideoEncoderFactory(encoder)
            .setVideoDecoderFactory(HardwareVideoDecoderFactory(egl.eglBaseContext)).createPeerConnectionFactory()
        val observer = PeerEvents()
        val receiver = object : PeerEvents() {
            override fun onTrack(transceiver: RtpTransceiver) {
                (transceiver.receiver.track() as? VideoTrack)?.addSink { decodedCount.incrementAndGet() }
            }
        }
        val config = PeerConnection.RTCConfiguration(emptyList()).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
        }
        val a = factory.createPeerConnection(config, observer)!!
        val b = factory.createPeerConnection(config, receiver)!!
        listOf(a, b).forEach { it.setAudioPlayout(false); it.setAudioRecording(false) }
        val source = factory.createVideoSource(true)
        source.adaptOutputFormat(540, 1212, SkydiveVideo.MAX_FPS)
        val track = factory.createVideoTrack("screen", source)
        a.addTransceiver(MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO,
            RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_ONLY))
        val sender = a.addTransceiver(track, RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_ONLY)).sender
        SkydiveVideo.configure(sender)
        val init = DataChannel.Init().apply { negotiated = true; id = 0 }
        val client = a.createDataChannel("", init)
        val server = b.createDataChannel("", init)
        val opened = CompletableDeferred<Unit>()
        val messages = Channel<String>(16)
        client.listen(CompletableDeferred()) { calls.post("event", it) }
        server.listen(opened) { messages.trySend(it) }
        val helper = SurfaceTextureHelper.create("StaticKeepalive", egl.eglBaseContext)
        helper.setTextureSize(540, 1212)
        val surface = Surface(helper.surfaceTexture)
        val gate = IdleCaptureGate(
            helper = helper,
            sink = source.capturerObserver,
            epochs = epochs,
            generation = epoch::get,
            isActive = active::get,
            formats = ResizeFence(540 to 1212),
            intervalMs = 400L
        )
        source.setVideoProcessor(gate.processor)
        fun drawOnce(color: Int) {
            val canvas = surface.lockHardwareCanvas()
            try { canvas.drawColor(color) } finally { surface.unlockCanvasAndPost(canvas) }
        }
        suspend fun nextPicture(window: Long): Long {
            while (true) {
                val (actual, stamp) = pictures.receive()
                if (actual == window) return stamp
                assertTrue("Unexpected window $actual", actual in 0L until window)
            }
        }
        try {
            withTimeout(20_000L) {
                val offer = Description().also { a.createOffer(it, MediaConstraints()) }.await()!!
                Description().also { a.setLocalDescription(it, offer) }.await()
                observer.gathered.await()
                Description().also { b.setRemoteDescription(it, a.localDescription) }.await()
                val answer = Description().also { b.createAnswer(it, MediaConstraints()) }.await()!!
                Description().also { b.setLocalDescription(it, answer) }.await()
                receiver.gathered.await()
                calls.post("start", JSONObject().put("id", "voice").put("task", "").put("ink", true))
                Description().also { a.setRemoteDescription(it, b.localDescription) }.await()
                opened.await()
                server.text("""{"type":"session.created","session":{"id":"voice"}}""")
                ready.await()
                gate.onCapturerStarted(true)
                helper.startListening { gate.onFrameCaptured(it) }

                // Draw one static frame; never redraw while testing voice-stop recovery.
                drawOnce(Color.BLUE)
                val t1 = nextPicture(7)
                while (decodedCount.get() < 1) delay(25)

                // A label proves t1 is usable without consuming it. Only stop retires it.
                server.text("""{"type":"computer.label.updated","label":"first","input_video_capture_ntp_ms":$t1}""")
                assertEquals("first", labels.receive())

                server.text("""{"type":"computer.commands","batch_seq":0,"updates":[{"op":"ready","command_id":"s1","command":{"type":"computer.stop"}}]}""")
                client.text(sent.receive())
                assertEquals("succeeded", JSONObject(messages.receive()).getJSONArray("results").getJSONObject(0).getString("status"))
                val decodedAtStop = decodedCount.get()

                // Stale timestamp t1 is rejected after voice stop.
                server.text("""{"type":"computer.commands","batch_seq":1,"updates":[{"op":"ready","command_id":"stale","input_video_capture_ntp_ms":$t1,"command":{"type":"computer.text","text":"stale"}}]}""")
                client.text(sent.receive())
                val staleResult = JSONObject(messages.receive()).getJSONArray("results").getJSONObject(0)
                assertEquals("skipped", staleResult.getString("status"))
                assertEquals("stale_context", staleResult.getString("code"))

                // Require both a later encoder output and receiver progress without redrawing.
                while (pictures.tryReceive().isSuccess) continue
                val t2 = nextPicture(7)
                assertTrue(t2 > t1)
                while (decodedCount.get() <= decodedAtStop) delay(25)
                server.text("""{"type":"computer.commands","batch_seq":2,"updates":[{"op":"ready","command_id":"c2","input_video_capture_ntp_ms":$t2,"command":{"type":"computer.text","text":"second"}}]}""")
                assertEquals("second", labels.receive())
                client.text(sent.receive())
                assertEquals("succeeded", JSONObject(messages.receive()).getJSONArray("results").getJSONObject(0).getString("status"))

                // Generation change 7 -> 8 without a new draw must NOT re-emit old pixels under generation 8.
                epoch.set(8L)
                calls.post("interrupt")
                delay(1_100L)
                assertFalse("Old pixels re-authorized at 8", encodedWindows.contains(8L))

                // Arm a real draw and observe an idle repeat at 8 before blocking.
                drawOnce(Color.RED)
                val atEight = nextPicture(8)
                assertTrue(nextPicture(8) > atEight)
                epoch.set(-1L)
                calls.post("interrupt")
                delay(200L)
                epoch.set(9L)
                calls.post("interrupt")
                delay(1_100L)
                assertFalse("Blocked window encoded", encodedWindows.contains(-1L))
                assertFalse("Old pixels re-authorized at 9", encodedWindows.contains(9L))

                // A genuine new draw while at generation 9 resumes delivery cleanly.
                drawOnce(Color.GREEN)
                assertTrue(nextPicture(9) > atEight)
            }
        } finally {
            active.set(false)
            helper.stopListening()
            ThreadUtils.invokeAtFrontUninterruptibly(helper.handler, Runnable { gate.onCapturerStopped() })
            source.setVideoProcessor(null)
            surface.release()
            helper.dispose()
            calls.close()
            client.unregisterObserver()
            server.unregisterObserver()
            client.dispose()
            server.dispose()
            a.dispose()
            b.dispose()
            epochs.clear()
            track.dispose()
            source.dispose()
            factory.dispose()
            egl.release()
        }
    }
}
