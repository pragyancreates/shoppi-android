package com.shoppi.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.shoppi.app.di.AppGraph
import com.shoppi.data.auth.SessionState
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class AppGraphTest {

    private lateinit var context: Context
    private lateinit var graph: AppGraph
    private lateinit var databaseName: String
    private lateinit var keyStoreFileName: String

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val suffix = System.nanoTime()
        databaseName = "shoppi_appgraph_test_" + suffix + ".db"
        keyStoreFileName = "shoppi_appgraph_test_" + suffix + ".preferences_pb"
        graph = AppGraph(
            context = context,
            databaseName = databaseName,
            keyStoreFileName = keyStoreFileName,
        )
    }

    @After
    fun tearDown() {
        try {
            if (::graph.isInitialized) {
                runBlocking { graph.databaseProvider.database() }.close()
            }
        } catch (_: Exception) {
        }
        try {
            context.deleteDatabase(databaseName)
        } catch (_: Exception) {
        }
        val dbPath = context.getDatabasePath(databaseName).path
        File(dbPath).delete()
        File(dbPath + "-journal").delete()
        File(dbPath + "-wal").delete()
        File(dbPath + "-shm").delete()
        if (::keyStoreFileName.isInitialized) {
            File(File(context.filesDir, "datastore"), keyStoreFileName).delete()
        }
    }

    @Test
    fun initCreatesRepositories() = runBlocking {
        val initialized = graph.init()

        assertThat(initialized).isSameInstanceAs(graph)
        assertThat(graph.dataStore).isNotNull()
        assertThat(graph.keyManager).isNotNull()
        assertThat(graph.databaseProvider).isNotNull()
        assertThat(graph.databaseProvider.database()).isNotNull()
        assertThat(graph.transactionRunner).isNotNull()
        assertThat(graph.outboxWriter).isNotNull()
        assertThat(graph.passwordHasher).isNotNull()
        assertThat(graph.companyDao).isNotNull()
        assertThat(graph.localUserDao).isNotNull()
        assertThat(graph.appSettingDao).isNotNull()
        assertThat(graph.accountRepository).isNotNull()
        assertThat(graph.authRepository).isNotNull()
        assertThat(graph.userRepository).isNotNull()
        assertThat(graph.onboardingRepository).isNotNull()
        assertThat(graph.sessionManager).isNotNull()
        assertThat(graph.sessionManager.state.value).isEqualTo(SessionState.Locked)
    }

    @Test
    fun onboardingCompletedIsFalseOnFreshDatabase() = runBlocking {
        graph.init()

        assertThat(graph.onboardingRepository.hasCompletedOnboarding()).isFalse()
    }

    @Test
    fun lastUserIdRoundTripsThroughRememberUserId() = runBlocking {
        graph.init()

        assertThat(graph.lastUserId()).isNull()

        graph.rememberUserId("user-42")
        assertThat(graph.lastUserId()).isEqualTo("user-42")

        graph.rememberUserId("user-43")
        assertThat(graph.lastUserId()).isEqualTo("user-43")
    }
}