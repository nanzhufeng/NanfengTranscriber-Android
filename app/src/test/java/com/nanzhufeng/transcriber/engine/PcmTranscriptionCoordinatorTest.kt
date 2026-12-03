package com.nanzhufeng.transcriber.engine

import com.nanzhufeng.transcriber.data.media.PcmAudioArtifact
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

class PcmTranscriptionCoordinatorTest {
    @Test
    fun `aggregates internal provider segments into one file level usage`() = runBlocking {
        val pcmFile = Files.createTempFile("qwen3-asr-pcm", ".pcm")
        Files.write(pcmFile, ByteArray(64_000))
        try {
            val coordinator = PcmTranscriptionCoordinator(
                engine = object : SpeechEngine {
                    override suspend fun loadModel(modelPath: Path) = LoadedModel(modelPath, 0L)

                    override suspend fun transcribe(
                        model: LoadedModel,
                        samples: FloatArray,
                        language: String?,
                    ) = EngineTranscript(
                        detectedLanguage = "zh",
                        segments = listOf(TranscriptSegment(0L, 1_000L, "结果")),
                        invocationUsage = EngineInvocationUsage(
                            requestCount = 1,
                            billableAudioMillis = 1_000L,
                            totalTokens = 10L,
                        ),
                    )

                    override fun releaseModel(model: LoadedModel) = Unit
                    override fun close() = Unit
                },
                chunkDurationMillis = 1_000L,
            )

            val result = coordinator.transcribe(
                artifact = PcmAudioArtifact(pcmFile, 16_000, 1, 32_000, 2_000L),
                model = LoadedModel(pcmFile, 0L),
                language = null,
            ) as PcmTranscriptionResult.Success

            assertEquals(2, result.requestCount)
            assertEquals(2_000L, result.billableAudioMillis)
            assertEquals(20L, result.totalTokens)
        } finally {
            Files.deleteIfExists(pcmFile)
        }
    }

    @Test
    fun `preserves engine failure code and safe message`() = runBlocking {
        val pcmFile = Files.createTempFile("qwen3-asr-pcm", ".pcm")
        Files.write(pcmFile, ByteArray(32_000))
        try {
            val coordinator = PcmTranscriptionCoordinator(
                engine = object : SpeechEngine {
                    override suspend fun loadModel(modelPath: Path) = LoadedModel(modelPath, 0L)

                    override suspend fun transcribe(
                        model: LoadedModel,
                        samples: FloatArray,
                        language: String?,
                    ): EngineTranscript = throw EngineTranscriptionException(
                        userMessage = "千问服务限流或额度不足，请稍后重试",
                        errorCode = "QWEN_HTTP_429",
                        safeTechnicalDetail = "http=429",
                    )

                    override fun releaseModel(model: LoadedModel) = Unit
                    override fun close() = Unit
                },
            )

            val result = coordinator.transcribe(
                artifact = PcmAudioArtifact(
                    path = pcmFile,
                    sampleRate = 16_000,
                    channels = 1,
                    sampleCount = 16_000,
                    durationMillis = 1_000L,
                ),
                model = LoadedModel(pcmFile, 0L),
                language = null,
            ) as PcmTranscriptionResult.Failure

            assertEquals("QWEN_HTTP_429", result.errorCode)
            assertEquals("千问服务限流或额度不足，请稍后重试", result.message)
            assertEquals("http=429", result.technicalDetail)
            assertEquals(0, result.requestCount)
        } finally {
            Files.deleteIfExists(pcmFile)
        }
    }

    @Test
    fun fiveMinuteBatchesCoverTheWholeFileAndReduceRequestsTenfold() = runBlocking {
        val file = Files.createTempFile("batch-coverage", ".pcm")
        java.nio.channels.FileChannel.open(file, java.nio.file.StandardOpenOption.WRITE).use {
            it.position(19_200_000L - 1); it.write(java.nio.ByteBuffer.wrap(byteArrayOf(0)))
        }
        val artifact = PcmAudioArtifact(file, 16_000, 1, 9_600_000L, 600_000L)
        fun engine() = object : SpeechEngine {
            override suspend fun loadModel(modelPath: Path) = LoadedModel(modelPath, 0)
            override suspend fun transcribe(model: LoadedModel, samples: FloatArray, language: String?) =
                EngineTranscript("zh", listOf(TranscriptSegment(0, samples.size * 1000L / 16000, "片段")),
                    EngineInvocationUsage(requestCount = 1, billableAudioMillis = samples.size * 1000L / 16000))
            override fun releaseModel(model: LoadedModel) = Unit
            override fun close() = Unit
        }
        try {
            val old = PcmTranscriptionCoordinator(engine(), 30_000).transcribe(artifact, LoadedModel(file, 0), null) as PcmTranscriptionResult.Success
            val next = PcmTranscriptionCoordinator(engine(), 300_000).transcribe(artifact, LoadedModel(file, 0), null) as PcmTranscriptionResult.Success
            assertEquals(20, old.requestCount)
            assertEquals(2, next.requestCount)
            assertEquals(9_600_000L, next.processedSamples)
            assertEquals(600_000L, next.transcript.segments.last().endMillis)
            assertEquals(old.billableAudioMillis, next.billableAudioMillis)
            val resumed = PcmTranscriptionCoordinator(engine(), 300_000, 30_000).transcribe(
                artifact, LoadedModel(file, 0), null,
                resume = PcmTranscriptionResume(processedSamples = 1_440_000L,
                    segments = listOf(TranscriptSegment(0, 90_000, "此前文字")))) as PcmTranscriptionResult.Success
            assertEquals(listOf(0L, 90_000L, 120_000L, 420_000L), resumed.transcript.segments.map { it.startMillis })
            assertEquals(600_000L, resumed.transcript.segments.last().endMillis)
            assertEquals(9_600_000L, resumed.processedSamples)
            assertEquals("此前文字", resumed.transcript.segments.first().text)
        } finally { Files.deleteIfExists(file) }
    }

    @Test
    fun parallelBatchesPreserveIdenticalSamplesOrderAndBoundedSessionOwnership() = runBlocking {
        val file = Files.createTempFile("parallel-order", ".pcm")
        val bytes = java.nio.ByteBuffer.allocate(128_000).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        repeat(64_000) { bytes.putShort(((it / 16_000 + 1) * 1000).toShort()) }
        Files.write(file, bytes.array())
        val firstGate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val secondGate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val entered = kotlinx.coroutines.channels.Channel<Long>(kotlinx.coroutines.channels.Channel.UNLIMITED)
        val active = java.util.concurrent.atomic.AtomicInteger()
        val maximum = java.util.concurrent.atomic.AtomicInteger()
        val released = java.util.concurrent.atomic.AtomicInteger()
        val engine = object : SpeechEngine {
            override suspend fun loadModel(modelPath: Path) = LoadedModel(modelPath, 0, java.util.concurrent.atomic.AtomicLong())
            override fun setChunkPosition(model: LoadedModel, processedSamples: Long) { (model.runtime as java.util.concurrent.atomic.AtomicLong).set(processedSamples) }
            override suspend fun transcribe(model: LoadedModel, samples: FloatArray, language: String?): EngineTranscript {
                val start = (model.runtime as java.util.concurrent.atomic.AtomicLong).get()
                val count = active.incrementAndGet(); maximum.updateAndGet { maxOf(it, count) }
                try {
                    entered.send(start)
                    if (start == 0L) firstGate.await()
                    if (start == 16_000L) secondGate.await()
                    return EngineTranscript("zh", listOf(TranscriptSegment(0, 1000, samples.contentHashCode().toString())))
                } finally { active.decrementAndGet() }
            }
            override fun releaseModel(model: LoadedModel) { released.incrementAndGet() }
            override fun close() = Unit
        }
        try {
            val checkpoints = java.util.Collections.synchronizedList(mutableListOf<Long>())
            val artifact = PcmAudioArtifact(file, 16_000, 1, 64_000, 4000)
            val running = async {
                PcmTranscriptionCoordinator(engine, 1000, parallelism = 2).transcribe(
                    artifact, engine.loadModel(file), null, onCheckpoint = { checkpoints.add(it.processedSamples) })
            }
            val starts = kotlinx.coroutines.withTimeout(3000) { setOf(entered.receive(), entered.receive()) }
            assertEquals(setOf(0L, 16_000L), starts)
            secondGate.complete(Unit)
            kotlinx.coroutines.delay(50)
            assertEquals(emptyList<Long>(), checkpoints.toList())
            firstGate.complete(Unit)
            val parallel = running.await() as PcmTranscriptionResult.Success
            assertEquals(listOf(16_000L, 32_000L, 48_000L, 64_000L), checkpoints.toList())
            assertEquals(2, maximum.get()); assertEquals(0, active.get()); assertEquals(4, released.get())
            val serial = PcmTranscriptionCoordinator(engine, 1000).transcribe(artifact, engine.loadModel(file), null) as PcmTranscriptionResult.Success
            assertEquals(serial.transcript, parallel.transcript)
            assertEquals(64_000L, parallel.processedSamples)
        } finally { Files.deleteIfExists(file) }
    }

    @Test
    fun cancellingParallelWorkReleasesBothSessionsWithoutCommittingPartialResults() = runBlocking {
        val file = Files.createTempFile("parallel-cancel", ".pcm"); Files.write(file, ByteArray(64_000))
        val entered = kotlinx.coroutines.channels.Channel<Unit>(2)
        val released = java.util.concurrent.atomic.AtomicInteger()
        val engine = object : SpeechEngine {
            override suspend fun loadModel(modelPath: Path) = LoadedModel(modelPath, 0)
            override suspend fun transcribe(model: LoadedModel, samples: FloatArray, language: String?): EngineTranscript {
                entered.send(Unit); kotlinx.coroutines.awaitCancellation()
            }
            override fun releaseModel(model: LoadedModel) { released.incrementAndGet() }
            override fun close() = Unit
        }
        try {
            var commits = 0
            val running = launch {
                PcmTranscriptionCoordinator(engine, 1000, parallelism = 2).transcribe(
                    PcmAudioArtifact(file, 16_000, 1, 32_000, 2000), LoadedModel(file, 0), null,
                    onCheckpoint = { commits++ })
            }
            kotlinx.coroutines.withTimeout(3000) { entered.receive(); entered.receive() }
            running.cancel(); running.join()
            assertEquals(0, commits); assertEquals(2, released.get())
        } finally { Files.deleteIfExists(file) }
    }
}
