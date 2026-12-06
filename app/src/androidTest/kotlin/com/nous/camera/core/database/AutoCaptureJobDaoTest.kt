package com.nous.camera.core.database

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4

@RunWith(AndroidJUnit4::class)
class AutoCaptureJobDaoTest {
    private lateinit var database: NousDatabase
    private lateinit var dao: AutoCaptureJobDao

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            NousDatabase::class.java,
        ).allowMainThreadQueries().build()
        dao = database.autoCaptureJobDao()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun duplicateDurableSourceIsIgnored() = runBlocking {
        val first = dao.insert(job(id = "first", sourceUri = "file:///capture.jpg"))
        val duplicate = dao.insert(job(id = "second", sourceUri = "file:///capture.jpg"))

        assertThat(first).isNotEqualTo(-1L)
        assertThat(duplicate).isEqualTo(-1L)
        assertThat(dao.getBySourceUri("file:///capture.jpg")?.id).isEqualTo("first")
    }

    @Test
    fun processingJobsAreRequeuedAfterProcessDeath() = runBlocking {
        dao.insert(job(id = "capture", sourceUri = "file:///capture.jpg"))
        dao.updateState(
            id = "capture",
            expectedState = AutoCaptureJobState.QUEUED.name,
            state = AutoCaptureJobState.PROCESSING.name,
            outputUri = null,
            originalUri = "file:///capture.jpg",
            errorMessage = null,
            updatedAtEpochMs = 2L,
            attempts = 1,
        )

        dao.requeueProcessing(now = 3L)

        assertThat(dao.nextQueued()?.id).isEqualTo("capture")
    }

    @Test
    fun retryMovesOnlyFailedJobsBackToQueue() = runBlocking {
        dao.insert(job(id = "capture", sourceUri = "content://camera/capture"))
        dao.updateState(
            id = "capture",
            expectedState = AutoCaptureJobState.QUEUED.name,
            state = AutoCaptureJobState.PROCESSING.name,
            outputUri = null,
            originalUri = "file:///capture.jpg",
            errorMessage = null,
            updatedAtEpochMs = 2L,
            attempts = 1,
        )
        dao.updateState(
            id = "capture",
            expectedState = AutoCaptureJobState.PROCESSING.name,
            state = AutoCaptureJobState.FAILED.name,
            outputUri = null,
            originalUri = "file:///capture.jpg",
            errorMessage = "decode failed",
            updatedAtEpochMs = 3L,
            attempts = 1,
        )

        val retried = dao.updateState(
            id = "capture",
            expectedState = AutoCaptureJobState.FAILED.name,
            state = AutoCaptureJobState.QUEUED.name,
            outputUri = null,
            originalUri = "file:///capture.jpg",
            errorMessage = null,
            updatedAtEpochMs = 4L,
            attempts = 1,
        )

        assertThat(retried).isEqualTo(1)
        assertThat(dao.nextQueued()?.id).isEqualTo("capture")
    }

    @Test
    fun terminalStateCannotBeRolledBackByStaleUpdate() = runBlocking {
        dao.insert(job(id = "capture", sourceUri = "content://camera/capture"))
        dao.updateState(
            id = "capture",
            expectedState = AutoCaptureJobState.QUEUED.name,
            state = AutoCaptureJobState.PROCESSING.name,
            outputUri = null,
            originalUri = "file:///capture.jpg",
            errorMessage = null,
            updatedAtEpochMs = 2L,
            attempts = 1,
        )
        dao.updateState(
            id = "capture",
            expectedState = AutoCaptureJobState.PROCESSING.name,
            state = AutoCaptureJobState.SAVED.name,
            outputUri = "content://media/enhanced",
            originalUri = "file:///capture.jpg",
            errorMessage = null,
            updatedAtEpochMs = 3L,
            attempts = 1,
        )

        val staleRetry = dao.updateState(
            id = "capture",
            expectedState = AutoCaptureJobState.FAILED.name,
            state = AutoCaptureJobState.QUEUED.name,
            outputUri = null,
            originalUri = "file:///capture.jpg",
            errorMessage = null,
            updatedAtEpochMs = 4L,
            attempts = 2,
        )

        assertThat(staleRetry).isEqualTo(0)
        assertThat(dao.getById("capture")?.state).isEqualTo(AutoCaptureJobState.SAVED.name)
    }

    @Test
    fun bytePreservingOriginalFallbackIsStoredAsTerminalOutput() = runBlocking {
        dao.insert(job(id = "capture", sourceUri = "content://camera/capture"))
        dao.updateState(
            id = "capture",
            expectedState = AutoCaptureJobState.QUEUED.name,
            state = AutoCaptureJobState.PROCESSING.name,
            outputUri = null,
            originalUri = "file:///capture.jpg",
            errorMessage = null,
            updatedAtEpochMs = 2L,
            attempts = 1,
        )

        val completed = dao.updateState(
            id = "capture",
            expectedState = AutoCaptureJobState.PROCESSING.name,
            state = AutoCaptureJobState.FALLBACK_SAVED.name,
            outputUri = "content://media/original-jpeg",
            originalUri = "file:///capture.jpg",
            errorMessage = "candidate rejected",
            updatedAtEpochMs = 3L,
            attempts = 1,
        )

        val saved = dao.getById("capture")
        assertThat(completed).isEqualTo(1)
        assertThat(saved?.state).isEqualTo(AutoCaptureJobState.FALLBACK_SAVED.name)
        assertThat(saved?.outputUri).isEqualTo("content://media/original-jpeg")
        assertThat(saved?.errorMessage).isEqualTo("candidate rejected")
    }

    private fun job(id: String, sourceUri: String) = AutoCaptureJobEntity(
        id = id,
        sourceUri = sourceUri,
        state = AutoCaptureJobState.QUEUED.name,
        outputUri = null,
        originalUri = sourceUri,
        errorMessage = null,
        createdAtEpochMs = 1L,
        updatedAtEpochMs = 1L,
        attempts = 0,
    )
}
