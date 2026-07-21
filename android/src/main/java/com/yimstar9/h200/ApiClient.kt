package com.yimstar9.h200

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class Clip(
    val startTime: Long,
    val endTime: Long,
    val localTime: String,
    val duration: Int,
    val filename: String,
    val downloadedOnServer: Boolean,
    val size: Long,
    val playUrl: String,
)

data class Job(val status: String, val message: String, val failed: Int)

class ApiClient(baseUrl: String) {
    private val baseUrl = baseUrl.trim().trimEnd('/')

    init {
        require(baseUrl.startsWith("http://") || baseUrl.startsWith("https://")) {
            "서버 주소는 http:// 또는 https://로 시작해야 합니다"
        }
    }

    fun url(path: String): String =
        if (path.startsWith("http://") || path.startsWith("https://")) path else "$baseUrl$path"

    fun list(date: String): List<Clip> {
        val query = URLEncoder.encode(date, Charsets.UTF_8.name())
        val json = request("GET", "/api/list?date=$query")
        val array = json.optJSONArray("clips") ?: JSONArray()
        return buildList(array.length()) {
            for (index in 0 until array.length()) {
                val item = array.getJSONObject(index)
                add(
                    Clip(
                        startTime = item.getLong("startTime"),
                        endTime = item.getLong("endTime"),
                        localTime = item.optString("localTime", "--:--:--"),
                        duration = item.optInt("duration", 0),
                        filename = item.optString("filename", "recording.mp4"),
                        downloadedOnServer = item.optBoolean("downloaded", false),
                        size = item.optLong("size", 0),
                        playUrl = item.getString("playUrl"),
                    ),
                )
            }
        }
    }

    fun startClipDownload(clip: Clip, date: String): String {
        val payload = JSONObject()
            .put("date", date)
            .put("startTime", clip.startTime)
            .put("endTime", clip.endTime)
            .put("skipExisting", true)
        return request("POST", "/api/download_clip", payload.toString()).getString("jobId")
    }

    fun waitForJob(jobId: String, onProgress: (String) -> Unit) {
        repeat(900) {
            val job = request("GET", "/api/job?id=$jobId")
            val status = job.optString("status")
            onProgress(job.optString("message", status))
            when {
                status == "done" && job.optInt("failed", 0) > 0 ->
                    throw IOException(job.optString("message", "서버 다운로드에 실패했습니다"))
                status == "done" -> return
                status == "error" ->
                    throw IOException(job.optString("message", "서버 다운로드 실패"))
            }
            Thread.sleep(1_000)
        }
        throw IOException("서버 다운로드 시간이 초과되었습니다")
    }

    fun download(
        playUrl: String,
        output: OutputStream,
        onProgress: (downloaded: Long, total: Long) -> Unit = { _, _ -> },
    ) {
        val connection = open("GET", playUrl)
        try {
            checkResponse(connection)
            val totalBytes = connection.contentLengthLong
            BufferedInputStream(connection.inputStream).use { input ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                var total = 0L
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                    total += count
                    onProgress(total, totalBytes)
                }
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun request(method: String, path: String, body: String? = null): JSONObject {
        val connection = open(method, path)
        try {
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            checkResponse(connection)
            return JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
        } finally {
            connection.disconnect()
        }
    }

    private fun open(method: String, path: String): HttpURLConnection {
        val target = url(path)
        return (URL(target).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15_000
            readTimeout = 60_000
            useCaches = false
            setRequestProperty("Accept", "application/json")
        }
    }

    private fun checkResponse(connection: HttpURLConnection) {
        if (connection.responseCode !in 200..299) {
            val detail = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
            throw IOException("서버 오류 ${connection.responseCode}: ${detail.take(160)}")
        }
    }
}
