package com.yimstar9.h200

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer

class Mp4Transcoder(private val context: Context) {
    private companion object {
        private const val NATIVE_AUDIO_TIMEOUT_MS = 45_000L
    }

    private data class EncodedSample(
        val data: ByteArray,
        val presentationTimeUs: Long,
        val flags: Int,
    )

    private data class EncodedAudio(
        val format: MediaFormat,
        val samples: List<EncodedSample>,
    )

    fun transcode(
        videoInput: File,
        audioInput: File?,
        audioPayloadType: Int?,
        output: File,
        onCompleted: () -> Unit,
        onError: (ExportException) -> Unit,
    ) {
        output.delete()
        val hasAudio = audioInput != null && audioPayloadType != null && audioInput.length() > 0
        val videoItem = EditedMediaItem.Builder(
            MediaItem.fromUri(Uri.fromFile(videoInput)),
        ).setRemoveAudio(true).build()

        fun startTransformer(withAudio: Boolean) {
            output.delete()
            val transformerBuilder = Transformer.Builder(context)
                .setVideoMimeType(MimeTypes.VIDEO_H264)
            if (withAudio) {
                transformerBuilder.setAudioMimeType(MimeTypes.AUDIO_AAC)
            }
            val transformer = transformerBuilder.addListener(object : Transformer.Listener {
                    override fun onCompleted(
                        composition: Composition,
                        exportResult: ExportResult,
                    ) {
                        onCompleted()
                    }

                    override fun onError(
                        composition: Composition,
                        exportResult: ExportResult,
                        exportException: ExportException,
                    ) {
                        output.delete()
                        if (withAudio) {
                            Log.w(
                                "H200",
                                "Audio MP4 composition failed; retrying video-only",
                                exportException,
                            )
                            startTransformer(withAudio = false)
                        } else {
                            try {
                                remuxVideoOnly(videoInput, output)
                                onCompleted()
                            } catch (remuxError: Exception) {
                                Log.e("H200", "Video-only MP4 remux failed", remuxError)
                                output.delete()
                                onError(exportException)
                            }
                        }
                    }
                })
                .build()

            if (withAudio) {
                checkNotNull(audioInput)
                val audioItem = EditedMediaItem.Builder(
                    MediaItem.fromUri(Uri.fromFile(audioInput)),
                ).setRemoveVideo(true).build()
                val composition = Composition.Builder(
                    EditedMediaItemSequence.withVideoFrom(listOf(videoItem)),
                    EditedMediaItemSequence.withAudioFrom(listOf(audioItem)),
                ).build()
                transformer.start(composition, output.absolutePath)
            } else {
                transformer.start(videoItem, output.absolutePath)
            }
        }

        if (hasAudio) {
            val input = checkNotNull(audioInput)
            Thread {
                try {
                    val deadlineMs = SystemClock.elapsedRealtime() + NATIVE_AUDIO_TIMEOUT_MS
                    muxWithNativeAac(
                        videoInput,
                        input,
                        audioSampleRate = readWavSampleRate(input),
                        output,
                        deadlineMs,
                    )
                    Handler(Looper.getMainLooper()).post(onCompleted)
                } catch (nativeError: Exception) {
                    Log.w(
                        "H200",
                        "Native G.711/AAC mux failed; using Media3 fallback",
                        nativeError,
                    )
                    output.delete()
                    Handler(Looper.getMainLooper()).post {
                        startTransformer(withAudio = true)
                    }
                }
            }.start()
        } else {
            startTransformer(withAudio = false)
        }
    }

    private fun readWavSampleRate(input: File): Int {
        input.inputStream().use { stream ->
            val header = ByteArray(44)
            check(stream.read(header) == header.size) { "WAV 헤더를 읽지 못했습니다" }
            return (header[24].toInt() and 0xff) or
                ((header[25].toInt() and 0xff) shl 8) or
                ((header[26].toInt() and 0xff) shl 16) or
                ((header[27].toInt() and 0xff) shl 24)
        }
    }

    private fun muxWithNativeAac(
        videoInput: File,
        audioInput: File,
        audioSampleRate: Int,
        output: File,
        deadlineMs: Long,
    ) {
        checkNativeAudioDeadline(deadlineMs)
        val encodedAudio = encodeWavPcmToAac(
            audioInput,
            audioSampleRate,
            deadlineMs,
        )
        check(encodedAudio.samples.isNotEmpty()) { "AAC 오디오 샘플이 없습니다" }

        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        try {
            extractor.setDataSource(videoInput.absolutePath)
            val videoTrack = (0 until extractor.trackCount).firstOrNull { index ->
                extractor.getTrackFormat(index)
                    .getString(MediaFormat.KEY_MIME)
                    ?.startsWith("video/") == true
            } ?: error("H200 MPEG-TS에 비디오 트랙이 없습니다")

            muxer = MediaMuxer(
                output.absolutePath,
                MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4,
            )
            val outputVideoTrack = muxer.addTrack(extractor.getTrackFormat(videoTrack))
            val outputAudioTrack = muxer.addTrack(encodedAudio.format)
            muxer.start()
            muxerStarted = true
            extractor.selectTrack(videoTrack)

            val videoBuffer = ByteBuffer.allocateDirect(4 * 1024 * 1024)
            var nextVideo = readVideoSample(extractor, videoBuffer)
            var audioIndex = 0
            while (nextVideo != null || audioIndex < encodedAudio.samples.size) {
                checkNativeAudioDeadline(deadlineMs)
                val nextAudio = encodedAudio.samples.getOrNull(audioIndex)
                if (
                    nextAudio != null &&
                    (nextVideo == null ||
                        nextAudio.presentationTimeUs <= nextVideo.presentationTimeUs)
                ) {
                    writeSample(muxer, outputAudioTrack, nextAudio)
                    audioIndex += 1
                } else {
                    writeSample(checkNotNull(muxer), outputVideoTrack, checkNotNull(nextVideo))
                    extractor.advance()
                    nextVideo = readVideoSample(extractor, videoBuffer)
                }
            }
        } finally {
            extractor.release()
            if (muxerStarted) {
                try {
                    muxer?.stop()
                } finally {
                    muxer?.release()
                }
            } else {
                muxer?.release()
            }
        }
    }

    private fun encodeWavPcmToAac(
        input: File,
        sampleRate: Int,
        deadlineMs: Long,
    ): EncodedAudio {
        check(sampleRate > 0) { "잘못된 오디오 샘플레이트: $sampleRate" }
        val pcm = readWavPcm(input)
        check(pcm.isNotEmpty()) { "WAV PCM 오디오 데이터가 없습니다" }
        check(pcm.size % 2 == 0) { "WAV PCM 데이터가 16비트 정렬이 아닙니다" }
        val pcmBytes = pcm.size
        val rawSampleCount = pcmBytes / 2

        checkNativeAudioDeadline(deadlineMs)

        val format = MediaFormat.createAudioFormat(
            MediaFormat.MIMETYPE_AUDIO_AAC,
            sampleRate,
            1,
        ).apply {
            setInteger(
                MediaFormat.KEY_AAC_PROFILE,
                MediaCodecInfo.CodecProfileLevel.AACObjectLC,
            )
            setInteger(MediaFormat.KEY_BIT_RATE, if (sampleRate >= 16000) 48_000 else 32_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16 * 1024)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        val samples = mutableListOf<EncodedSample>()
        var outputFormat: MediaFormat? = null
        var inputOffset = 0
        var inputEosQueued = false
        var outputEos = false
        var codecStarted = false
        val bufferInfo = MediaCodec.BufferInfo()
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            codecStarted = true
            while (!outputEos) {
                checkNativeAudioDeadline(deadlineMs)
                if (!inputEosQueued) {
                    val inputIndex = codec.dequeueInputBuffer(1_000)
                    if (inputIndex >= 0) {
                        val inputBuffer = checkNotNull(codec.getInputBuffer(inputIndex))
                        inputBuffer.clear()
                        if (inputOffset < pcm.size) {
                            var count = minOf(inputBuffer.remaining(), pcm.size - inputOffset)
                            count -= count % 2
                            check(count > 0) { "AAC 입력 버퍼가 너무 작습니다" }
                            inputBuffer.put(pcm, inputOffset, count)
                            val ptsUs = (inputOffset / 2L) * 1_000_000L / sampleRate
                            codec.queueInputBuffer(inputIndex, 0, count, ptsUs, 0)
                            inputOffset += count
                        } else {
                            codec.queueInputBuffer(
                                inputIndex,
                                0,
                                0,
                                (rawSampleCount * 1_000_000L) / sampleRate,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                            )
                            inputEosQueued = true
                        }
                    }
                }

                when (val outputIndex = codec.dequeueOutputBuffer(bufferInfo, 1_000)) {
                    MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        outputFormat = codec.outputFormat
                    }
                    else -> if (outputIndex >= 0) {
                        if (
                            bufferInfo.size > 0 &&
                            bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0
                        ) {
                            val outputBuffer = checkNotNull(codec.getOutputBuffer(outputIndex))
                            outputBuffer.position(bufferInfo.offset)
                            outputBuffer.limit(bufferInfo.offset + bufferInfo.size)
                            val data = ByteArray(bufferInfo.size)
                            outputBuffer.get(data)
                            samples += EncodedSample(
                                data,
                                bufferInfo.presentationTimeUs,
                                bufferInfo.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME,
                            )
                        }
                        outputEos = bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        codec.releaseOutputBuffer(outputIndex, false)
                    }
                }
            }
        } finally {
            try {
                if (codecStarted) codec.stop()
            } finally {
                codec.release()
            }
        }
        return EncodedAudio(
            format = checkNotNull(outputFormat) { "AAC 출력 포맷을 받지 못했습니다" },
            samples = samples,
        )
    }

    private fun readWavPcm(input: File): ByteArray {
        input.inputStream().use { stream ->
            val header = ByteArray(44)
            check(stream.read(header) == header.size) { "WAV 헤더를 읽지 못했습니다" }
            check(header.copyOfRange(0, 4).contentEquals("RIFF".toByteArray(Charsets.US_ASCII))) {
                "WAV RIFF 헤더가 아닙니다"
            }
            check(header.copyOfRange(8, 12).contentEquals("WAVE".toByteArray(Charsets.US_ASCII))) {
                "WAV WAVE 헤더가 아닙니다"
            }
            return stream.readBytes()
        }
    }

    private fun readVideoSample(
        extractor: MediaExtractor,
        buffer: ByteBuffer,
    ): EncodedSample? {
        buffer.clear()
        val size = extractor.readSampleData(buffer, 0)
        if (size < 0) return null
        buffer.position(0)
        buffer.limit(size)
        val data = ByteArray(size)
        buffer.get(data)
        return EncodedSample(
            data,
            extractor.sampleTime.coerceAtLeast(0L),
            extractor.sampleFlags,
        )
    }

    private fun writeSample(
        muxer: MediaMuxer,
        track: Int,
        sample: EncodedSample,
    ) {
        val buffer = ByteBuffer.wrap(sample.data)
        val info = MediaCodec.BufferInfo().apply {
            set(0, sample.data.size, sample.presentationTimeUs, sample.flags)
        }
        muxer.writeSampleData(track, buffer, info)
    }

    private fun checkNativeAudioDeadline(deadlineMs: Long) {
        check(SystemClock.elapsedRealtime() <= deadlineMs) {
            "네이티브 오디오 변환 시간 초과 (${NATIVE_AUDIO_TIMEOUT_MS / 1000}초)"
        }
    }

    /**
     * Last-resort path for H200 streams which Media3 Transformer cannot encode.
     * The H200 video track is already H.264, so Android can copy it into MP4
     * without involving the audio encoder or a second video encoder.
     */
    private fun remuxVideoOnly(input: File, output: File) {
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        try {
            extractor.setDataSource(input.absolutePath)
            val videoTrack = (0 until extractor.trackCount).firstOrNull { index ->
                extractor.getTrackFormat(index)
                    .getString(android.media.MediaFormat.KEY_MIME)
                    ?.startsWith("video/") == true
            } ?: error("H200 MPEG-TS에 비디오 트랙이 없습니다")

            muxer = MediaMuxer(
                output.absolutePath,
                MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4,
            )
            val outputTrack = muxer.addTrack(extractor.getTrackFormat(videoTrack))
            muxer.start()
            muxerStarted = true
            extractor.selectTrack(videoTrack)

            val buffer = ByteBuffer.allocateDirect(1024 * 1024)
            val bufferInfo = MediaCodec.BufferInfo()
            var samples = 0
            while (true) {
                buffer.clear()
                val sampleSize = extractor.readSampleData(buffer, 0)
                if (sampleSize < 0) break
                bufferInfo.set(
                    0,
                    sampleSize,
                    extractor.sampleTime.coerceAtLeast(0L),
                    extractor.sampleFlags,
                )
                muxer.writeSampleData(outputTrack, buffer, bufferInfo)
                samples += 1
                extractor.advance()
            }
            check(samples > 0) { "H200 MPEG-TS에 샘플이 없습니다" }
        } finally {
            extractor.release()
            if (muxerStarted) {
                try {
                    muxer?.stop()
                } finally {
                    muxer?.release()
                }
            } else {
                muxer?.release()
            }
        }
    }

    fun writeWav(
        input: File,
        output: File,
        payloadType: Int,
        sampleRate: Int,
    ) {
        val pcm = ByteArrayOutputStreamBuilder()
        input.inputStream().use { source ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val count = source.read(buffer)
                if (count < 0) break
                for (index in 0 until count) {
                    val sample = if (payloadType == 0) {
                        decodePcmu(buffer[index].toInt())
                    } else {
                        decodePcma(buffer[index].toInt())
                    }
                    pcm.write(sample and 0xFF)
                    pcm.write((sample shr 8) and 0xFF)
                }
            }
        }
        val pcmBytes = pcm.toByteArray()
        FileOutputStream(output).use { stream ->
            stream.write("RIFF".toByteArray(Charsets.US_ASCII))
            writeInt(stream, 36 + pcmBytes.size)
            stream.write("WAVEfmt ".toByteArray(Charsets.US_ASCII))
            writeInt(stream, 16)
            writeShort(stream, 1)
            writeShort(stream, 1)
            writeInt(stream, sampleRate)
            writeInt(stream, sampleRate * 2)
            writeShort(stream, 2)
            writeShort(stream, 16)
            stream.write("data".toByteArray(Charsets.US_ASCII))
            writeInt(stream, pcmBytes.size)
            stream.write(pcmBytes)
        }
    }

    private fun decodePcma(value: Int): Int {
        val sample = (value and 0xFF) xor 0x55
        var magnitude = ((sample and 0x0F) shl 4) + 8
        val segment = (sample and 0x70) shr 4
        if (segment > 0) magnitude += 0x100
        if (segment > 1) magnitude = magnitude shl (segment - 1)
        return if ((sample and 0x80) == 0) -magnitude else magnitude
    }

    private fun decodePcmu(value: Int): Int {
        val sample = (value and 0xFF) xor 0xFF
        var magnitude = ((sample and 0x0F) shl 3) + 0x84
        magnitude = magnitude shl ((sample and 0x70) shr 4)
        return if ((sample and 0x80) != 0) 0x84 - magnitude else magnitude - 0x84
    }

    private fun writeInt(stream: FileOutputStream, value: Int) {
        stream.write(value and 0xFF)
        stream.write((value shr 8) and 0xFF)
        stream.write((value shr 16) and 0xFF)
        stream.write((value shr 24) and 0xFF)
    }

    private fun writeShort(stream: FileOutputStream, value: Int) {
        stream.write(value and 0xFF)
        stream.write((value shr 8) and 0xFF)
    }

    private class ByteArrayOutputStreamBuilder {
        private val bytes = java.io.ByteArrayOutputStream()
        fun write(value: Int) = bytes.write(value)
        fun toByteArray(): ByteArray = bytes.toByteArray()
    }
}
