package com.yimstar9.h200

import android.content.Context
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import org.json.JSONArray
import java.io.File

data class H200Settings(
    val host: String,
    val user: String,
    val password: String,
    val cloudPassword: String,
    val deviceId: String = "",
)

data class DirectDownload(
    val videoFile: File,
    val audioFile: File,
    val videoBytes: Long,
    val audioBytes: Long,
    val audioPayloadType: Int?,
    val audioSampleRate: Int,
)

class DirectH200Client(private val context: Context) {
    fun list(settings: H200Settings, date: String): List<Clip> {
        if (!Python.isStarted()) {
            Python.start(AndroidPlatform(context))
        }
        val result = Python.getInstance()
            .getModule("direct_h200")
            .callAttr(
                "list_clips",
                settings.host,
                settings.user,
                settings.password,
                settings.cloudPassword,
                date,
                settings.deviceId,
            )
            .toString()
        val array = JSONArray(result)
        return buildList(array.length()) {
            for (index in 0 until array.length()) {
                val item = array.getJSONObject(index)
                add(
                    Clip(
                        startTime = item.getLong("startTime"),
                        endTime = item.getLong("endTime"),
                        localTime = item.optString("localTime", "--:--:--"),
                        duration = item.optInt("duration", 0),
                        filename = item.optString("filename", ""),
                        downloadedOnServer = false,
                        size = 0,
                        playUrl = "",
                    ),
                )
            }
        }
    }

    fun download(
        settings: H200Settings,
        clip: Clip,
        videoFile: File,
        audioFile: File,
    ): DirectDownload {
        if (!Python.isStarted()) {
            Python.start(AndroidPlatform(context))
        }
        val result = Python.getInstance()
            .getModule("direct_h200")
            .callAttr(
                "download_clip",
                settings.host,
                settings.user,
                settings.password,
                settings.cloudPassword,
                settings.deviceId,
                clip.startTime,
                clip.endTime,
                videoFile.absolutePath,
                audioFile.absolutePath,
            )
            .toString()
        val item = org.json.JSONObject(result)
        return DirectDownload(
            videoFile = videoFile,
            audioFile = audioFile,
            videoBytes = item.optLong("videoBytes", videoFile.length()),
            audioBytes = item.optLong("audioBytes", audioFile.length()),
            audioPayloadType = if (item.isNull("audioPayloadType")) {
                null
            } else {
                item.optInt("audioPayloadType")
            },
            audioSampleRate = item.optInt("audioSampleRate", 8_000),
        )
    }
}
