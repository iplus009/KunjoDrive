package com.novo.drive.desktop.media

import com.novo.drive.core.bridge.AudioTrackItem
import com.novo.drive.core.crypto.StreamCrypto
import com.novo.drive.core.crypto.WrappedKeyRepository
import com.novo.drive.core.dispatchers.DispatcherProvider
import com.novo.drive.core.telegram.TelegramClient
import com.novo.drive.data.local.dao.FilePartDao
import com.novo.drive.data.local.entity.FilePartEntity
import com.novo.drive.domain.model.BackupState
import com.novo.drive.domain.model.DriveFile
import com.novo.drive.domain.model.FileCategory
import com.novo.drive.domain.model.UserPreferences
import com.novo.drive.domain.repository.FileRepository
import com.novo.drive.domain.repository.SettingsRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy
import java.nio.file.Files

class DesktopAudioPlayerTest {

    private lateinit var tempDir: File
    private lateinit var streamServer: MediaStreamServer

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("kunjodrive-desktop-audio").toFile()
        streamServer = MediaStreamServer()
    }

    @After
    fun tearDown() {
        streamServer.stop()
        tempDir.deleteRecursively()
    }

    private inline fun <reified T : Any> unused(): T = Proxy.newProxyInstance(
        T::class.java.classLoader,
        arrayOf(T::class.java)
    ) { _, method, _ -> throw UnsupportedOperationException(method.name) } as T

    private class FakeBackend : DesktopIplusAudioPlayer.Backend {
        private var _listener: DesktopIplusAudioPlayer.Backend.Listener? = null
        val listener: DesktopIplusAudioPlayer.Backend.Listener? get() = _listener
        val playedMrls = mutableListOf<String>()
        val soughtPositions = mutableListOf<Long>()
        val volumeHistory = mutableListOf<Int>()
        val rateHistory = mutableListOf<Float>()
        var pauseCount = 0
        var resumeCount = 0
        var stopCount = 0
        var releaseCount = 0

        override fun setListener(listener: DesktopIplusAudioPlayer.Backend.Listener) {
            this._listener = listener
        }

        override fun play(mrl: String) {
            playedMrls += mrl
            listener?.onPlaying(null, null, null, null)
        }

        override fun pause() {
            pauseCount++
            listener?.onPaused()
        }

        override fun resume() {
            resumeCount++
            listener?.onPlaying(null, null, null, null)
        }

        override fun stop() {
            stopCount++
        }

        override fun seekTo(positionMs: Long) {
            soughtPositions += positionMs
            listener?.onTimeChanged(positionMs)
        }

        override fun setVolumePercent(percent: Int) {
            volumeHistory += percent
        }

        override fun setRate(rate: Float) {
            rateHistory += rate
        }

        override fun release() {
            releaseCount++
        }
    }

    private fun testDispatchers(): DispatcherProvider = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.Unconfined
        override val io: CoroutineDispatcher = Dispatchers.Unconfined
        override val default: CoroutineDispatcher = Dispatchers.Unconfined
    }

    private fun buildPlayer(
        files: Map<String, DriveFile> = emptyMap(),
        initialPrefs: UserPreferences = UserPreferences(),
        backend: FakeBackend = FakeBackend()
    ): Triple<DesktopIplusAudioPlayer, FakeBackend, MutableStateFlow<UserPreferences>> {
        val prefsFlow = MutableStateFlow(initialPrefs)
        val settingsRepo = object : SettingsRepository by unused() {
            override val preferences: Flow<UserPreferences> = prefsFlow
            override suspend fun update(transform: (UserPreferences) -> UserPreferences) {
                prefsFlow.value = transform(prefsFlow.value)
            }
        }
        val fileRepo = object : FileRepository by unused() {
            override suspend fun getFile(id: String): DriveFile? = files[id]
        }
        val filePartDao = object : FilePartDao by unused() {
            override suspend fun partsOf(fileId: String): List<FilePartEntity> = emptyList()
        }
        val player = DesktopIplusAudioPlayer(
            fileRepository = fileRepo,
            filePartDao = filePartDao,
            telegramClient = unused<TelegramClient>(),
            streamCrypto = StreamCrypto(),
            wrappedKeyRepository = unused<WrappedKeyRepository>(),
            mediaStreamServer = streamServer,
            settingsRepository = settingsRepo,
            dispatchers = testDispatchers()
        )
        player.backendFactoryOverride = { backend }
        return Triple(player, backend, prefsFlow)
    }

    private fun sampleDriveFile(
        id: String,
        name: String,
        localPath: String? = null,
        remoteFileId: String? = null,
        sizeBytes: Long = 4096L
    ) = DriveFile(
        id = id,
        folderId = null,
        name = name,
        sizeBytes = sizeBytes,
        mimeType = "audio/mpeg",
        category = FileCategory.AUDIO,
        localPath = localPath,
        contentHash = null,
        chatId = if (remoteFileId != null) 100L else null,
        messageId = if (remoteFileId != null) 1L else null,
        remoteFileId = remoteFileId,
        remoteUniqueId = null,
        backupState = BackupState.BACKED_UP,
        isHidden = false,
        isArchived = false,
        isFavorite = false,
        isEncrypted = false,
        width = null,
        height = null,
        durationMs = 120_000L,
        trashedAt = null,
        iconFileId = null,
        createdAt = 1L,
        modifiedAt = 1L,
        addedAt = 1L
    )

    @Test
    fun `playQueue preserves streamUri and plays local audio via backend`() = runBlocking {
        val audioFile = File(tempDir, "track1.mp3").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val (player, backend, _) = buildPlayer()

        player.playQueue(
            listOf(
                AudioTrackItem(
                    fileId = "local:${audioFile.absolutePath}",
                    title = "track1.mp3",
                    artist = "Studio Artist",
                    sizeBytes = 4L,
                    streamUri = audioFile.toURI().toString()
                )
            ),
            startIndex = 0
        )

        val state = player.currentAudio.value
        assertNotNull(state)
        assertEquals("track1.mp3", state?.title)
        assertEquals(4L, state?.sizeBytes)
        assertEquals(audioFile.toURI().toString(), state?.streamUri)
        assertTrue(state?.isPlaying == true)
        assertTrue(player.isMiniPlayerVisible.value)
        assertEquals(listOf(audioFile.absolutePath), backend.playedMrls)
    }

    @Test
    fun `remote audio serves via MediaStreamServer and stopAudio releases resources`() = runBlocking {
        val remoteFile = sampleDriveFile(id = "r1", name = "cloud.mp3", remoteFileId = "remote-123")
        val (player, backend, _) = buildPlayer(files = mapOf("r1" to remoteFile))

        player.playAudio("r1", "cloud.mp3")

        val servedMrl = backend.playedMrls.singleOrNull()
        assertNotNull(servedMrl)
        assertTrue(servedMrl!!.startsWith("http://127.0.0.1:"))

        player.stopAudio()
        assertNull(player.currentAudio.value)
        assertFalse(player.isMiniPlayerVisible.value)
        assertEquals(1, backend.stopCount)
        assertEquals(1, backend.releaseCount)
    }

    @Test
    fun `shuffle with repeat off terminates cleanly after all tracks finish`() = runBlocking {
        val f1 = File(tempDir, "a.mp3").apply { writeBytes(byteArrayOf(1)) }
        val f2 = File(tempDir, "b.mp3").apply { writeBytes(byteArrayOf(2)) }
        val queue = listOf(
            AudioTrackItem("t1", "a.mp3", streamUri = f1.toURI().toString(), sizeBytes = 1L),
            AudioTrackItem("t2", "b.mp3", streamUri = f2.toURI().toString(), sizeBytes = 1L)
        )
        val (player, backend, _) = buildPlayer()
        player.toggleShuffle()
        player.playQueue(queue, 0)
        assertEquals("t1", player.currentAudio.value?.fileId)

        backend.listener?.onFinished()
        assertEquals("t2", player.currentAudio.value?.fileId)

        backend.listener?.onFinished()
        val endState = player.currentAudio.value
        assertNotNull(endState)
        assertFalse(endState!!.isPlaying)
        assertEquals(0L, endState.currentPositionMs)
        assertTrue(backend.soughtPositions.contains(0L))
    }

    @Test
    fun `resumeAudio after finished restarts track from zero`() = runBlocking {
        val f1 = File(tempDir, "solo.mp3").apply { writeBytes(byteArrayOf(1)) }
        val (player, backend, _) = buildPlayer()
        player.playQueue(
            listOf(AudioTrackItem("s1", "solo.mp3", streamUri = f1.toURI().toString(), sizeBytes = 1L)),
            0
        )
        backend.listener?.onTimeChanged(45_000L)
        backend.listener?.onFinished()
        assertFalse(player.currentAudio.value!!.isPlaying)

        val playsBefore = backend.playedMrls.size
        player.resumeAudio()
        assertTrue(player.currentAudio.value!!.isPlaying)
        assertEquals(0L, player.currentAudio.value!!.currentPositionMs)
        assertTrue(backend.playedMrls.size > playsBefore)
    }

    @Test
    fun `speed and boost persist to SettingsRepository and drive backend`() = runBlocking {
        val f1 = File(tempDir, "dsp.mp3").apply { writeBytes(byteArrayOf(1)) }
        val (player, backend, prefsFlow) = buildPlayer()
        player.playQueue(
            listOf(AudioTrackItem("d1", "dsp.mp3", streamUri = f1.toURI().toString(), sizeBytes = 1L)),
            0
        )

        player.setPlaybackSpeed(1.25f)
        player.setAudioBoost(1.5f)
        delay(350L)

        assertEquals(1.25f, player.playbackSpeed.value, 0.001f)
        assertEquals(1.5f, player.audioBoostMultiplier.value, 0.001f)
        assertTrue(backend.rateHistory.contains(1.25f))
        assertTrue(backend.volumeHistory.contains(150))
        val saved = prefsFlow.first()
        assertEquals(1.25f, saved.audioPlaybackSpeed, 0.001f)
        assertEquals(1.5f, saved.audioBoostMultiplier, 0.001f)
    }

    @Test
    fun `SUB account limit blocks oversized cloud audio stream with errorMessage`() = runBlocking {
        val largeRemote = sampleDriveFile(
            id = "big",
            name = "symphony.flac",
            remoteFileId = "rem-big",
            sizeBytes = 120L * 1024L * 1024L
        )
        val (player, backend, _) = buildPlayer(
            files = mapOf("big" to largeRemote),
            initialPrefs = UserPreferences(kunjoAccountType = "SUB", kunjoMaxStreamSizeMb = 50)
        )

        player.playAudio("big", "symphony.flac")

        val state = player.currentAudio.value
        assertNotNull(state)
        assertFalse(state!!.isPlaying)
        assertNotNull(state.errorMessage)
        assertTrue(backend.playedMrls.isEmpty())
    }
}
