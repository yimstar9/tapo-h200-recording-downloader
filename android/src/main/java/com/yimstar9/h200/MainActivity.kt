package com.yimstar9.h200

import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.text.InputType
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : Activity() {
    companion object {
        private const val CACHE_FORMAT_VERSION = "audio3"
        private const val H200_HOST_KEY = "h200_host"
        private const val H200_USER_KEY = "h200_user"
        private const val H200_PASSWORD_KEY = "h200_password"
        private const val H200_CLOUD_PASSWORD_KEY = "h200_cloud_password"
        private const val H200_DEVICE_ID_KEY = "h200_device_id"
    }

    private val executor = Executors.newSingleThreadExecutor()
    private val dateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    private lateinit var root: LinearLayout
    private lateinit var h200Header: LinearLayout
    private lateinit var h200Host: EditText
    private lateinit var findH200Button: Button
    private lateinit var h200SettingsButton: Button
    private lateinit var playerFrame: FrameLayout
    private lateinit var dateButton: Button
    private lateinit var status: TextView
    private lateinit var clipsBox: LinearLayout
    private lateinit var dateControls: LinearLayout
    private lateinit var listTitle: TextView
    private lateinit var clipsScroll: android.widget.ScrollView
    private lateinit var statusScroll: android.widget.ScrollView
    private lateinit var video: PlayerView
    private lateinit var playerActions: LinearLayout
    private lateinit var timeline: SeekBar
    private lateinit var playPauseButton: Button
    private lateinit var volumeButton: Button
    private lateinit var settingsButton: Button
    private lateinit var fullscreenButton: Button
    private lateinit var downloadButton: ImageButton
    private var selectedDate = dateFormat.format(Calendar.getInstance().time)
    private var clips: List<Clip> = emptyList()
    private var activeClip: Clip? = null
    private var activeVideoFile: File? = null
    private var mediaPlayer: ExoPlayer? = null
    private var busy = false
    private var fullscreen = false
    private var directDownloadFile: File? = null
    private var directDownloadName = "recording.ts"
    private val hidePlayerActions = Runnable {
        if (::playerActions.isInitialized) playerActions.visibility = View.GONE
    }
    private val updateTimeline = object : Runnable {
        override fun run() {
            if (!::timeline.isInitialized) return
            val player = mediaPlayer
            if (player == null) {
                timeline.max = 0
                timeline.progress = 0
                return
            }
            val duration = player.duration
            if (duration > 0) {
                val max = duration.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                timeline.max = max
                timeline.progress = player.currentPosition.coerceIn(0, max.toLong()).toInt()
            }
            timeline.postDelayed(this, 500)
        }
    }
    private val updateDirectDownloadStatus = object : Runnable {
        override fun run() {
            val file = directDownloadFile
            if (file == null || !busy) return
            status.text = formatDownloadStatus(
                "H200 영상 수신 중",
                directDownloadName,
                file.length(),
                0,
            )
            root.postDelayed(this, 500)
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        buildUi()
        if (hasSavedH200Settings()) {
            loadClips()
        } else {
            status.text = "H200 연결 설정을 입력하세요"
            root.post { showH200Settings() }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        root.requestApplyInsets()
        root.requestLayout()
        playerFrame.requestLayout()
        video.requestLayout()
    }

    private fun buildUi() {
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
            setOnApplyWindowInsetsListener { view, insets ->
                val topInset = if (Build.VERSION.SDK_INT >= 30) {
                    insets.getInsets(WindowInsets.Type.statusBars()).top
                } else {
                    @Suppress("DEPRECATION")
                    insets.systemWindowInsetTop
                }
                val bottomInset = if (Build.VERSION.SDK_INT >= 30) {
                    insets.getInsets(WindowInsets.Type.navigationBars()).bottom
                } else {
                    @Suppress("DEPRECATION")
                    insets.systemWindowInsetBottom
                }
                view.setPadding(dp(8), dp(8) + topInset, dp(8), dp(8) + bottomInset)
                insets
            }
        }
        h200Host = EditText(this).apply {
            setSingleLine(true)
            setText(getPreferences(Context.MODE_PRIVATE).getString(
                H200_HOST_KEY,
                "",
            ))
            hint = "H200 주소 (예: 172.25.0.6)"
        }
        h200SettingsButton = Button(this).apply {
            text = "⚙"
            textSize = 20f
            contentDescription = "H200 연결 설정"
            setOnClickListener { showH200Settings() }
        }
        findH200Button = Button(this).apply {
            text = "찾기"
            contentDescription = "같은 네트워크에서 H200 찾기"
            setOnClickListener { findH200() }
        }
        h200Header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(h200Host, LinearLayout.LayoutParams(0, dp(54), 1f))
            addView(findH200Button, LinearLayout.LayoutParams(dp(68), dp(54)))
            addView(h200SettingsButton, LinearLayout.LayoutParams(dp(58), dp(54)))
        }
        root.addView(h200Header, LinearLayout.LayoutParams(-1, dp(54)))

        playerFrame = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }
        video = PlayerView(this).apply {
            setBackgroundColor(Color.BLACK)
            setUseController(false)
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            setShutterBackgroundColor(Color.BLACK)
            setOnClickListener { showPlayerActions() }
        }
        playerFrame.addView(video, FrameLayout.LayoutParams(-1, -1))

        playerActions = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.argb(190, 0, 0, 0))
            setPadding(dp(4), 0, dp(4), dp(2))
        }
        timeline = SeekBar(this).apply {
            max = 0
            setPadding(dp(4), 0, dp(4), 0)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) = Unit
                override fun onStartTrackingTouch(seekBar: SeekBar) {
                    playerActions.removeCallbacks(hidePlayerActions)
                }
                override fun onStopTrackingTouch(seekBar: SeekBar) {
                    mediaPlayer?.seekTo(seekBar.progress.toLong())
                    showPlayerActions()
                }
            })
        }
        playPauseButton = playerButton("▶") { togglePlayback() }
        playPauseButton.textSize = 20f
        volumeButton = playerButton("🔊") { toggleVolume() }
        volumeButton.textSize = 18f
        settingsButton = playerButton("⚙") { showSettings() }
        settingsButton.textSize = 20f
        fullscreenButton = playerButton("⛶") { toggleFullscreen() }
        fullscreenButton.textSize = 22f
        downloadButton = playerIconButton(R.drawable.ic_download, "기기에 저장") { downloadCurrentVideo() }
        playerActions.addView(timeline, LinearLayout.LayoutParams(-1, dp(30)))
        val controlRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
        }
        controlRow.addView(playPauseButton, LinearLayout.LayoutParams(dp(48), dp(48)))
        controlRow.addView(volumeButton, LinearLayout.LayoutParams(dp(48), dp(48)))
        controlRow.addView(
            View(this),
            LinearLayout.LayoutParams(0, dp(48), 1f),
        )
        controlRow.addView(settingsButton, LinearLayout.LayoutParams(dp(48), dp(48)))
        controlRow.addView(downloadButton, LinearLayout.LayoutParams(dp(48), dp(48)))
        controlRow.addView(fullscreenButton, LinearLayout.LayoutParams(dp(48), dp(48)))
        playerActions.addView(controlRow, LinearLayout.LayoutParams(-1, dp(48)))
        playerFrame.addView(
            playerActions,
            FrameLayout.LayoutParams(-1, dp(80)).apply { gravity = Gravity.BOTTOM },
        )
        playerActions.visibility = View.GONE
        playerFrame.setOnClickListener { showPlayerActions() }
        root.addView(playerFrame, LinearLayout.LayoutParams(-1, 0, 3f))

        dateControls = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
        }
        dateButton = Button(this).apply { text = selectedDate; setOnClickListener { chooseDate() } }
        dateControls.addView(dateButton, LinearLayout.LayoutParams(-1, dp(50)))
        root.addView(dateControls, LinearLayout.LayoutParams(-1, dp(54)))

        status = TextView(this).apply {
            text = "준비 중"
            gravity = Gravity.TOP or Gravity.START
            setPadding(0, dp(4), 0, dp(4))
        }
        statusScroll = android.widget.ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = true
            isScrollbarFadingEnabled = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(status, FrameLayout.LayoutParams(-1, -2))
        }
        root.addView(statusScroll, LinearLayout.LayoutParams(-1, dp(68)))

        listTitle = TextView(this).apply {
            text = "영상 목록"
            textSize = 16f
            setPadding(dp(4), 0, dp(4), dp(4))
        }
        root.addView(listTitle, LinearLayout.LayoutParams(-1, dp(30)))

        clipsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        clipsScroll = android.widget.ScrollView(this).apply {
            addView(clipsBox)
            isFillViewport = true
        }
        root.addView(clipsScroll, LinearLayout.LayoutParams(-1, 0, 1f))
        downloadButton.isEnabled = false
        setContentView(root)
        root.requestApplyInsets()
    }

    private fun playerButton(label: String, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            textSize = 12f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.TRANSPARENT)
            setPadding(dp(2), 0, dp(2), 0)
            setMinimumHeight(0)
            setMinimumWidth(0)
            setOnClickListener { onClick() }
        }

    private fun playerIconButton(icon: Int, description: String, onClick: () -> Unit): ImageButton =
        ImageButton(this).apply {
            setImageResource(icon)
            contentDescription = description
            setColorFilter(Color.WHITE)
            setBackgroundColor(Color.TRANSPARENT)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setMinimumHeight(0)
            setMinimumWidth(0)
            setOnClickListener { onClick() }
        }

    private fun showPlayerActions() {
        if (!::playerActions.isInitialized) return
        playerActions.visibility = View.VISIBLE
        playerActions.removeCallbacks(hidePlayerActions)
        playerActions.postDelayed(hidePlayerActions, 3_000)
    }

    private fun chooseDate() {
        val parsed = Calendar.getInstance().apply {
            time = dateFormat.parse(selectedDate) ?: time
        }
        DatePickerDialog(this, { _, year, month, day ->
            selectedDate = "%04d-%02d-%02d".format(Locale.US, year, month + 1, day)
            dateButton.text = selectedDate
            loadClips()
        }, parsed.get(Calendar.YEAR), parsed.get(Calendar.MONTH), parsed.get(Calendar.DAY_OF_MONTH)).show()
    }

    private fun loadClips() {
        if (busy) return
        val settings = try {
            validatedH200Settings(allowEmptyHost = true)
        } catch (error: IllegalArgumentException) {
            status.text = error.message ?: "H200 연결 설정을 입력하세요"
            return
        }
        activeClip = null
        activeVideoFile = null
        releasePlayer()
        downloadButton.isEnabled = false
        saveH200Settings(settings)
        setBusy(true, "H200 연결 중\n녹화 목록 조회 중")
        executor.execute {
            try {
                val client = DirectH200Client(applicationContext)
                val connection = client.find(settings)
                val resolved = settings.copy(
                    host = connection.host,
                    deviceId = connection.deviceId,
                )
                val result = client.list(resolved, selectedDate)
                runOnUiThread {
                    applyConnection(resolved, connection)
                    clips = result
                    renderClips()
                    setBusy(false, "직접 조회 성공 · ${result.size}개 녹화")
                }
            } catch (error: Exception) {
                showError(error)
            }
        }
    }

    private fun findH200() {
        if (busy) return
        val settings = try {
            validatedH200Settings(allowEmptyHost = true)
        } catch (error: IllegalArgumentException) {
            status.text = error.message ?: "H200 연결 설정을 입력하세요"
            root.post { showH200Settings() }
            return
        }
        checkH200(settings.copy(host = ""))
    }

    private fun checkH200(settings: H200Settings) {
        if (busy) return
        setBusy(true, if (settings.host.isBlank()) {
            "같은 네트워크에서 H200 검색 중"
        } else {
            "H200 연결 확인 중"
        })
        executor.execute {
            try {
                val client = DirectH200Client(applicationContext)
                val connection = client.find(settings)
                val resolved = settings.copy(
                    host = connection.host,
                    deviceId = connection.deviceId,
                )
                runOnUiThread {
                    applyConnection(resolved, connection)
                    setBusy(false, connectionStatus(connection))
                }
            } catch (error: Exception) {
                showError(error)
            }
        }
    }

    private fun applyConnection(settings: H200Settings, info: H200ConnectionInfo) {
        h200Host.setText(info.host)
        saveH200Settings(settings)
    }

    private fun connectionStatus(info: H200ConnectionInfo): String {
        val selected = info.alias.ifBlank { info.model.ifBlank { info.deviceId } }
        return "H200 연결 성공: ${info.host}\n" +
            "카메라 ${info.cameras.size}개 · 선택됨: $selected\n" +
            "D230 device_id: ${info.deviceId}"
    }

    private fun renderClips() {
        clipsBox.removeAllViews()
        listTitle.text = "영상 목록 (${clips.size}개)"
        if (clips.isEmpty()) {
            clipsBox.addView(TextView(this).apply { text = "녹화 영상이 없습니다"; setPadding(0, dp(12), 0, dp(12)) })
            return
        }
        clips.forEachIndexed { index, clip ->
            val button = Button(this).apply {
                val cached = cachedVideoFile(clip)
                val previousCached = previousCachedVideoFile(clip)
                val legacyCached = legacyCachedVideoFile(clip)
                val downloaded = if (
                    (cached.isFile && cached.length() > 0) ||
                    (previousCached.isFile && previousCached.length() > 0) ||
                    (legacyCached.isFile && legacyCached.length() > 0)
                ) {
                    " · ✓ 다운로드됨"
                } else {
                    ""
                }
                text = "${clip.localTime} · ${clip.duration}초$downloaded"
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                setOnClickListener { prepareAndPlay(index) }
            }
            clipsBox.addView(button, LinearLayout.LayoutParams(-1, dp(54)))
        }
    }

    private fun prepareAndPlay(index: Int) {
        if (busy) return
        val clip = clips.getOrNull(index) ?: return
        val settings = try {
            validatedH200Settings()
        } catch (error: IllegalArgumentException) {
            status.text = error.message ?: "H200 연결 설정을 입력하세요"
            return
        }
        val stem = clipStem(clip)
                val cached = cachedVideoFile(clip)
        if (cached.exists() && cached.length() > 0) {
            activeClip = clip
            activeVideoFile = cached
            startCachedPlayback(cached)
            video.requestFocus()
            showPlayerActions()
            return
        }

        val videoTs = File(cacheDir, "$stem.ts")
        val audioRaw = File(cacheDir, "$stem.audio")
        val audioWav = File(cacheDir, "$stem.wav")
        directDownloadFile = videoTs
        directDownloadName = "$stem.ts"
        root.removeCallbacks(updateDirectDownloadStatus)
        root.post(updateDirectDownloadStatus)
        setBusy(true, "H200 영상 다운로드 중\n${shortFilename(stem)}\n변환 준비 중")
        executor.execute {
            try {
                val directDownload = DirectH200Client(applicationContext).download(
                    settings,
                    clip,
                    videoTs,
                    audioRaw,
                )
                val transcoder = Mp4Transcoder(applicationContext)
                val wav = if (
                    directDownload.audioBytes > 0 &&
                    directDownload.audioPayloadType != null
                ) {
                    transcoder.writeWav(
                        audioRaw,
                        audioWav,
                        directDownload.audioPayloadType,
                        directDownload.audioSampleRate,
                    )
                    audioWav
                } else {
                    null
                }
                runOnUiThread {
                    directDownloadFile = null
                    root.removeCallbacks(updateDirectDownloadStatus)
                    val audioLabel = if (directDownload.audioBytes > 0) {
                        val codec = when (directDownload.audioPayloadType) {
                            0 -> "PCMU"
                            8 -> "PCMA"
                            else -> "G.711"
                        }
                        "오디오 ${formatBytes(directDownload.audioBytes)} · $codec ${directDownload.audioSampleRate}Hz"
                    } else {
                        "오디오 데이터 없음"
                    }
                    status.text = "MP4 변환 중\n${shortFilename(stem)}\n$audioLabel"
                    try {
                        transcoder.transcode(
                            videoTs,
                            wav,
                            directDownload.audioPayloadType,
                            cached,
                            onCompleted = {
                                videoTs.delete()
                                audioRaw.delete()
                                audioWav.delete()
                                activeClip = clip
                                activeVideoFile = cached
                                renderClips()
                                startCachedPlayback(cached)
                                video.requestFocus()
                                showPlayerActions()
                            },
                            onError = { error ->
                                videoTs.delete()
                                audioRaw.delete()
                                audioWav.delete()
                                showError(error)
                            },
                        )
                    } catch (error: Exception) {
                        videoTs.delete()
                        audioRaw.delete()
                        audioWav.delete()
                        showError(error)
                    }
                }
            } catch (error: Exception) {
                runOnUiThread {
                    directDownloadFile = null
                    root.removeCallbacks(updateDirectDownloadStatus)
                }
                videoTs.delete()
                audioRaw.delete()
                audioWav.delete()
                showError(error)
            }
        }
    }

    private fun downloadCurrentVideo() {
        if (busy) return
        val clip = activeClip
        val videoFile = activeVideoFile
        if (clip == null || videoFile == null || !videoFile.exists()) {
            status.text = "먼저 영상을 선택하세요"
            return
        }
        setBusy(true, "기기에 저장 중")
        executor.execute {
            try {
                saveCachedVideo(videoFile, clip)
                runOnUiThread {
                    downloadButton.contentDescription = "저장됨"
                    setBusy(false, "기기에 저장됨: ${clip.localTime}")
                }
            } catch (error: Exception) {
                showError(error)
            }
        }
    }

    private fun togglePlayback() {
        val player = mediaPlayer ?: return
        if (player.isPlaying) {
            player.pause()
            playPauseButton.text = "▶"
        } else {
            player.play()
            playPauseButton.text = "⏸"
        }
        showPlayerActions()
    }

    private fun toggleVolume() {
        val player = mediaPlayer ?: return
        if (player.volume > 0f) {
            player.volume = 0f
            volumeButton.text = "🔇"
        } else {
            player.volume = 1f
            volumeButton.text = "🔊"
        }
        showPlayerActions()
    }

    private fun showSettings() {
        val player = mediaPlayer ?: return
        val labels = arrayOf("0.5배속", "1.0배속", "1.5배속", "2.0배속")
        val speeds = floatArrayOf(0.5f, 1.0f, 1.5f, 2.0f)
        AlertDialog.Builder(this)
            .setTitle("재생 속도")
            .setItems(labels) { _, which ->
                player.setPlaybackSpeed(speeds[which])
                showPlayerActions()
            }
            .show()
    }

    private fun startCachedPlayback(file: File) {
        releasePlayer()
        val renderersFactory = DefaultRenderersFactory(this)
            .setEnableDecoderFallback(true)
        mediaPlayer = ExoPlayer.Builder(this, renderersFactory).build().also { player ->
            video.player = player
            volumeButton.text = "🔊"
            player.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    when (playbackState) {
                        Player.STATE_READY -> {
                            playPauseButton.text = "⏸"
                            setBusy(false, "재생 중: ${activeClip?.localTime ?: ""}")
                        }
                        Player.STATE_ENDED -> playPauseButton.text = "▶"
                    }
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    playPauseButton.text = if (isPlaying) "⏸" else "▶"
                }

                override fun onPlayerError(error: PlaybackException) {
                    file.delete()
                    releasePlayer()
                    setBusy(false, "영상 재생 실패: ${error.errorCodeName}")
                }
            })
            player.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
            player.prepare()
            player.playWhenReady = true
        }
        timeline.removeCallbacks(updateTimeline)
        timeline.post(updateTimeline)
    }

    private fun releasePlayer() {
        if (::timeline.isInitialized) {
            timeline.removeCallbacks(updateTimeline)
            timeline.max = 0
            timeline.progress = 0
        }
        video.player = null
        mediaPlayer?.release()
        mediaPlayer = null
    }

    @Suppress("DEPRECATION")
    private fun toggleFullscreen() {
        fullscreen = !fullscreen
        val visibility = if (fullscreen) View.GONE else View.VISIBLE
        h200Header.visibility = visibility
        dateControls.visibility = visibility
        statusScroll.visibility = visibility
        listTitle.visibility = visibility
        clipsScroll.visibility = visibility

        (playerFrame.layoutParams as LinearLayout.LayoutParams).apply {
            height = 0
            weight = if (fullscreen) 1f else 3f
        }.also { playerFrame.layoutParams = it }

        window.decorView.systemUiVisibility = if (fullscreen) {
            View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        } else {
            View.SYSTEM_UI_FLAG_VISIBLE
        }
        fullscreenButton.text = "⛶"
    }

    private fun saveCachedVideo(videoFile: File, clip: Clip): Uri {
        val safeName = "h200-${clip.startTime}.mp4"
        runOnUiThread {
            status.text = formatDownloadStatus(
                "휴대폰에 저장 중",
                safeName,
                0,
                videoFile.length(),
            )
        }
        if (Build.VERSION.SDK_INT >= 29) {
            findSavedVideo(safeName)?.let { existingUri ->
                runOnUiThread {
                    status.text = "이미 기기에 저장됨\n$safeName"
                }
                return existingUri
            }
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, safeName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/H200")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: error("휴대폰 저장 공간을 열 수 없습니다")
            try {
                contentResolver.openOutputStream(uri)?.use { output ->
                    videoFile.inputStream().use { input -> input.copyTo(output) }
                } ?: error("영상 파일을 열 수 없습니다")
                values.clear()
                values.put(MediaStore.Video.Media.IS_PENDING, 0)
                contentResolver.update(uri, values, null, null)
                return uri
            } catch (error: Exception) {
                contentResolver.delete(uri, null, null)
                throw error
            }
        }
        val file = File(getExternalFilesDir(Environment.DIRECTORY_MOVIES), safeName)
        if (file.isFile && file.length() == videoFile.length()) {
            return Uri.fromFile(file)
        }
        videoFile.copyTo(file, overwrite = true)
        return Uri.fromFile(file)
    }

    private fun findSavedVideo(displayName: String): Uri? {
        if (Build.VERSION.SDK_INT < 29) return null
        val collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(MediaStore.Video.Media._ID)
        val selection = "${MediaStore.Video.Media.DISPLAY_NAME} = ?" +
            " AND ${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?" +
            " AND ${MediaStore.Video.Media.IS_PENDING} = 0"
        contentResolver.query(
            collection,
            projection,
            selection,
            arrayOf(displayName, "Movies/H200%"),
            "${MediaStore.Video.Media.DATE_ADDED} DESC",
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                return ContentUris.withAppendedId(
                    collection,
                    cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)),
                )
            }
        }
        return null
    }

    private fun clipStem(clip: Clip): String =
        "h200-$CACHE_FORMAT_VERSION-${clip.startTime}-${clip.endTime}"

    private fun cachedVideoFile(clip: Clip): File =
        File(cacheDir, "${clipStem(clip)}.mp4")

    private fun previousCachedVideoFile(clip: Clip): File =
        File(cacheDir, "h200-audio1-${clip.startTime}-${clip.endTime}.mp4")

    private fun legacyCachedVideoFile(clip: Clip): File =
        File(cacheDir, "h200-${clip.startTime}-${clip.endTime}.mp4")

    private fun hasSavedH200Settings(): Boolean =
        getPreferences(Context.MODE_PRIVATE)
            .getString(H200_HOST_KEY, "")
            .orEmpty()
            .isNotBlank()

    private fun showH200Settings() {
        val preferences = getPreferences(Context.MODE_PRIVATE)
        val user = EditText(this).apply {
            setSingleLine(true)
            hint = "Tapo 사용자 이름"
            setText(preferences.getString(H200_USER_KEY, "admin"))
        }
        val password = EditText(this).apply {
            setSingleLine(true)
            hint = "H200/카메라 계정 비밀번호"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(preferences.getString(H200_PASSWORD_KEY, ""))
        }
        val cloudPassword = EditText(this).apply {
            setSingleLine(true)
            hint = "Tapo cloud 비밀번호 (같으면 비워도 됨)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(preferences.getString(H200_CLOUD_PASSWORD_KEY, ""))
        }
        val deviceId = EditText(this).apply {
            setSingleLine(true)
            hint = "D230 device_id (선택)"
            setText(preferences.getString(H200_DEVICE_ID_KEY, ""))
        }
        val fields = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), 0, dp(24), 0)
            addView(user, LinearLayout.LayoutParams(-1, dp(52)))
            addView(password, LinearLayout.LayoutParams(-1, dp(52)))
            addView(cloudPassword, LinearLayout.LayoutParams(-1, dp(52)))
            addView(deviceId, LinearLayout.LayoutParams(-1, dp(52)))
        }
        AlertDialog.Builder(this)
            .setTitle("H200 직접 연결 설정")
            .setMessage("H200 주소는 상단에 입력하세요. 비밀번호는 앱 내부 설정에 저장됩니다.")
            .setView(fields)
            .setNegativeButton("취소", null)
            .setNeutralButton("연결 확인") { _, _ ->
                val passwordValue = password.text.toString()
                val hostValue = h200Host.text.toString().trim()
                val checkSettings = try {
                    require(passwordValue.isNotBlank()) {
                        "H200 연결 설정에서 비밀번호를 입력하세요"
                    }
                    require(!hostValue.contains("://")) {
                        "H200 주소에는 http://를 붙이지 마세요"
                    }
                    H200Settings(
                        host = hostValue,
                        user = user.text.toString().trim().ifBlank { "admin" },
                        password = passwordValue,
                        cloudPassword = cloudPassword.text.toString().ifBlank { passwordValue },
                        deviceId = deviceId.text.toString().trim(),
                    )
                } catch (error: IllegalArgumentException) {
                    status.text = error.message ?: "연결 설정을 확인하세요"
                    return@setNeutralButton
                }
                checkH200(checkSettings)
            }
            .setPositiveButton("저장하고 조회") { _, _ ->
                preferences.edit()
                    .putString(H200_HOST_KEY, h200Host.text.toString().trim())
                    .putString(H200_USER_KEY, user.text.toString().trim())
                    .putString(H200_PASSWORD_KEY, password.text.toString())
                    .putString(H200_CLOUD_PASSWORD_KEY, cloudPassword.text.toString())
                    .putString(H200_DEVICE_ID_KEY, deviceId.text.toString().trim())
                    .apply()
                loadClips()
            }
            .show()
    }

    private fun validatedH200Settings(allowEmptyHost: Boolean = false): H200Settings {
        val host = h200Host.text.toString().trim()
        if (!allowEmptyHost) {
            require(host.isNotBlank()) { "H200 주소를 입력하세요" }
        }
        require(!host.contains("://")) { "H200 주소에는 http://를 붙이지 마세요" }
        val preferences = getPreferences(Context.MODE_PRIVATE)
        val user = preferences.getString(H200_USER_KEY, "admin").orEmpty().ifBlank { "admin" }
        val password = preferences.getString(H200_PASSWORD_KEY, "").orEmpty()
        require(password.isNotBlank()) { "H200 연결 설정에서 비밀번호를 입력하세요" }
        val cloudPassword = preferences.getString(H200_CLOUD_PASSWORD_KEY, "")
            .orEmpty()
            .ifBlank { password }
        return H200Settings(
            host = host,
            user = user,
            password = password,
            cloudPassword = cloudPassword,
            deviceId = preferences.getString(H200_DEVICE_ID_KEY, "").orEmpty(),
        )
    }

    private fun saveH200Settings(settings: H200Settings) {
        getPreferences(Context.MODE_PRIVATE).edit()
            .putString(H200_HOST_KEY, settings.host)
            .putString(H200_USER_KEY, settings.user)
            .putString(H200_PASSWORD_KEY, settings.password)
            .putString(H200_CLOUD_PASSWORD_KEY, settings.cloudPassword)
            .putString(H200_DEVICE_ID_KEY, settings.deviceId)
            .apply()
    }

    private fun formatBytes(value: Long): String =
        "%.1f MB".format(Locale.US, value / (1024.0 * 1024.0))

    private fun shortFilename(value: String): String {
        val name = value.substringAfterLast('/').ifBlank { "recording.mp4" }
        return if (name.length <= 28) name else "${name.take(25)}..."
    }

    private fun formatDownloadStatus(
        title: String,
        filename: String,
        downloaded: Long,
        total: Long,
    ): String {
        val progress = if (total > 0) {
            val percent = (downloaded.toDouble() / total * 100).toInt().coerceIn(0, 100)
            "$percent% · ${formatBytes(downloaded)} / ${formatBytes(total)}"
        } else {
            formatBytes(downloaded)
        }
        return "$title\n${shortFilename(filename)}\n$progress"
    }

    private fun setBusy(value: Boolean, message: String) {
        busy = value
        status.text = message
        h200Host.isEnabled = !value
        findH200Button.isEnabled = !value
        h200SettingsButton.isEnabled = !value
        dateButton.isEnabled = !value
        val playerReady = !value && activeClip != null && mediaPlayer != null
        playPauseButton.isEnabled = playerReady
        volumeButton.isEnabled = playerReady
        settingsButton.isEnabled = playerReady
        fullscreenButton.isEnabled = playerReady
        downloadButton.isEnabled = playerReady
        timeline.isEnabled = playerReady
    }

    private fun showError(error: Exception) {
        Log.e("H200", "direct operation failed", error)
        runOnUiThread {
            setBusy(false, "오류: ${error.message ?: "알 수 없는 오류"}")
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (fullscreen) {
            toggleFullscreen()
        } else {
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        directDownloadFile = null
        root.removeCallbacks(updateDirectDownloadStatus)
        releasePlayer()
        executor.shutdownNow()
        super.onDestroy()
    }
}
