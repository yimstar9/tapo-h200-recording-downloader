package com.yimstar9.h200

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkAddress
import android.util.Log
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors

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

data class H200CameraInfo(
    val deviceId: String,
    val alias: String,
    val model: String,
    val mac: String,
)

data class H200ConnectionInfo(
    val host: String,
    val deviceId: String,
    val alias: String,
    val model: String,
    val cameras: List<H200CameraInfo>,
)

class DirectH200Client(private val context: Context) {
    fun find(settings: H200Settings): H200ConnectionInfo {
        val hosts = if (settings.host.isBlank()) {
            H200NetworkScanner.find(context)
        } else {
            listOf(settings.host)
        }
        if (hosts.isEmpty()) {
            error("현재 네트워크에서 H200 후보를 찾지 못했습니다")
        }

        var lastError: Exception? = null
        for (host in hosts) {
            try {
                return check(settings.copy(host = host))
            } catch (error: Exception) {
                lastError = error
                Log.w("H200", "H200 후보 연결 실패: $host", error)
            }
        }
        throw IllegalStateException(
            "H200에 연결하지 못했습니다${lastError?.message?.let { ": $it" } ?: ""}",
            lastError,
        )
    }

    fun check(settings: H200Settings): H200ConnectionInfo {
        require(settings.host.isNotBlank()) { "H200 주소가 비어 있습니다" }
        val item = pythonModule()
            .callAttr(
                "connection_info",
                settings.host,
                settings.user,
                settings.password,
                settings.cloudPassword,
                settings.deviceId,
            )
            .toString()
        val json = JSONObject(item)
        val cameraArray = json.optJSONArray("cameras") ?: JSONArray()
        val cameras = buildList(cameraArray.length()) {
            for (index in 0 until cameraArray.length()) {
                val camera = cameraArray.getJSONObject(index)
                add(
                    H200CameraInfo(
                        deviceId = camera.optString("deviceId"),
                        alias = camera.optString("alias"),
                        model = camera.optString("model"),
                        mac = camera.optString("mac"),
                    ),
                )
            }
        }
        return H200ConnectionInfo(
            host = json.optString("host", settings.host),
            deviceId = json.optString("deviceId"),
            alias = json.optString("alias"),
            model = json.optString("model"),
            cameras = cameras,
        )
    }

    fun list(settings: H200Settings, date: String): List<Clip> {
        val result = pythonModule()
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
        val result = pythonModule()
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

    private fun pythonModule() = if (!Python.isStarted()) {
        Python.start(AndroidPlatform(context))
        Python.getInstance().getModule("direct_h200")
    } else {
        Python.getInstance().getModule("direct_h200")
    }
}

private object H200NetworkScanner {
    private const val CONNECT_TIMEOUT_MS = 350
    private const val MAX_WORKERS = 32

    fun find(context: Context): List<String> {
        val manager = context.getSystemService(ConnectivityManager::class.java)
            ?: error("네트워크 상태를 확인할 수 없습니다")
        val network = manager.activeNetwork
            ?: error("연결된 네트워크가 없습니다")
        val properties = manager.getLinkProperties(network)
            ?: error("현재 네트워크 주소를 확인할 수 없습니다")
        val localAddresses = properties.linkAddresses
            .mapNotNull { it.toIpv4Host() }
        val gatewayAddresses = properties.routes
            .mapNotNull { route ->
                val gateway = route.gateway as? Inet4Address ?: return@mapNotNull null
                val host = gateway.hostAddress ?: return@mapNotNull null
                if (host == "0.0.0.0") null else Ipv4Host(host, 24)
            }
        val candidates = (localAddresses + gatewayAddresses)
            .flatMap { it.scanCandidates() }
            .distinct()
            .sorted()
        if (candidates.isEmpty()) return emptyList()

        val workers = Executors.newFixedThreadPool(
            minOf(MAX_WORKERS, candidates.size),
        )
        return try {
            val futures = candidates.map { host ->
                host to workers.submit<Boolean> { hasH200Port(host) }
            }
            futures.mapNotNull { (host, future) ->
                try {
                    if (future.get()) host else null
                } catch (_: Exception) {
                    null
                }
            }
        } finally {
            workers.shutdownNow()
        }
    }

    private fun hasH200Port(host: String): Boolean =
        canConnect(host, 443) || canConnect(host, 8_800)

    private fun canConnect(host: String, port: Int): Boolean = try {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
        }
        true
    } catch (_: Exception) {
        false
    }

    private fun LinkAddress.toIpv4Host(): Ipv4Host? {
        val address = address as? Inet4Address ?: return null
        return Ipv4Host(address.hostAddress ?: return null, prefixLength)
    }

    private data class Ipv4Host(val address: String, val prefixLength: Int) {
        fun scanCandidates(): List<String> {
            val bytes = address.split('.').map(String::toLong)
            if (bytes.size != 4 || bytes.any { it !in 0L..255L }) return emptyList()
            val ip = bytes.fold(0L) { result, byte -> (result shl 8) or byte }
            val scanPrefix = prefixLength.coerceAtLeast(24).coerceAtMost(30)
            val ranges = mutableSetOf(ip and (0xffffffffL shl (32 - scanPrefix)))
            if (prefixLength < 24) {
                val networkBits = prefixLength.coerceIn(1, 30)
                ranges += ip and (0xffffffffL shl (32 - networkBits))
            }
            return ranges.flatMap { network ->
                val hostBits = 32 - scanPrefix
                val scanNetwork = network and (0xffffffffL shl hostBits)
                val broadcast = scanNetwork + (1L shl hostBits) - 1
                (scanNetwork + 1 until broadcast)
                    .map(::formatIpv4)
                    .filter { it != address }
            }.distinct()
        }

        private fun formatIpv4(value: Long): String = listOf(
            (value shr 24) and 0xff,
            (value shr 16) and 0xff,
            (value shr 8) and 0xff,
            value and 0xff,
        ).joinToString(".")
    }
}
