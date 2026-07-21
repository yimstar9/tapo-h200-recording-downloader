package com.yimstar9.h200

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
        val transformerBuilder = Transformer.Builder(context)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
        if (hasAudio) {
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
                    onError(exportException)
                }
            })
            .build()
        val videoItem = EditedMediaItem.Builder(
            MediaItem.fromUri(Uri.fromFile(videoInput)),
        ).setRemoveAudio(true).build()
        if (hasAudio) {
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
