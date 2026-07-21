package com.yimstar9.h200

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaMuxer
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

        startTransformer(withAudio = hasAudio)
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
