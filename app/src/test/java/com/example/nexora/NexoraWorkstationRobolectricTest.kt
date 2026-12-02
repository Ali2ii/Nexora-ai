package com.example.nexora

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.R
import com.example.nexora.data.db.NexoraDatabase
import com.example.nexora.data.db.ServerSettingsEntity
import com.example.nexora.data.repo.NexoraRepository
import com.example.nexora.documents.LocalRagEngine
import com.example.nexora.hardware.HardwareDiagnosticsProvider
import com.example.nexora.inference.BackendRegistry
import com.example.nexora.security.ApiKeyManager
import com.example.nexora.server.LocalHttpServer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.HttpURLConnection
import java.net.URL

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NexoraWorkstationRobolectricTest {

    private lateinit var context: Context
    private lateinit var db: NexoraDatabase
    private lateinit var repo: NexoraRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, NexoraDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repo = NexoraRepository(db)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `app branding string matches Nexora AI`() {
        assertEquals("Nexora AI", context.getString(R.string.app_name))
    }

    @Test
    fun `local RAG indexes pages retrieves accurate citation and never invents matches`() = runBlocking {
        val rag = LocalRagEngine(context, repo)
        val col = repo.ensureDefaultCollection()

        val doc = rag.indexPlainTextDocument(
            collectionId = col.id,
            title = "Dimensity Architecture Guide",
            content = "Page one discusses MediaTek Dimensity 8300 Ultra ARM64 cores and LPDDR5X memory bandwidth.\u000C" +
                "Page two covers Mali-G615 MC6 Vulkan shader compute pipelines and local thermal budgets."
        ).getOrThrow()

        assertEquals("INDEXED", doc.indexStatus)
        assertEquals(2, doc.pageCount)
        assertTrue(doc.chunkCount >= 2)

        val hits = rag.search(col.id, "Mali-G615 Vulkan shader thermal")
        assertTrue(hits.isNotEmpty())
        assertEquals(2, hits.first().chunk.pageNumber)
        assertEquals("Dimensity Architecture Guide", hits.first().chunk.documentTitle)

        // Completely unrelated query must NOT fabricate citations
        val noHits = rag.search(col.id, "quantum banana submarine recipe")
        assertTrue(noHits.isEmpty())
    }

    @Test
    fun `api key manager encrypts verifies and revokes keys securely`() = runBlocking {
        val manager = ApiKeyManager(repo)
        val created = manager.createApiKey("Linux Mint")
        assertTrue(created.plaintextKey.startsWith("nxr_"))

        val verified = manager.verifyBearerToken(created.plaintextKey)
        assertNotNull(verified)
        assertEquals(created.entity.id, verified?.id)

        assertNull(manager.verifyBearerToken("nxr_wrong_token"))

        val decrypted = manager.revealKeySecret(created.entity)
        assertEquals(created.plaintextKey, decrypted)

        repo.revokeApiKey(created.entity.id)
        assertNull(manager.verifyBearerToken(created.plaintextKey))
    }

    @Test
    fun `local HTTP server enforces bearer auth and serves OpenAI endpoints on localhost`() = runBlocking {
        val hw = HardwareDiagnosticsProvider(context)
        val registry = BackendRegistry()
        val keyMgr = ApiKeyManager(repo)
        val rag = LocalRagEngine(context, repo)
        val server = LocalHttpServer(context, repo, registry, hw, keyMgr, rag)

        val key = keyMgr.createApiKey("Test Client")
        val port = 18435
        val started = server.start(
            ServerSettingsEntity(port = port, allowLanAccess = false, requireAuth = true)
        ).getOrThrow()
        assertTrue(started.isRunning)

        try {
            // 1. Public /health works
            val healthConn = URL("http://127.0.0.1:$port/health").openConnection() as HttpURLConnection
            assertEquals(200, healthConn.responseCode)
            healthConn.disconnect()

            // 2. Unauthenticated /v1/models rejected with 401
            val unauthConn = URL("http://127.0.0.1:$port/v1/models").openConnection() as HttpURLConnection
            assertEquals(401, unauthConn.responseCode)
            unauthConn.disconnect()

            // 3. Authenticated /server/status succeeds with honest backend reporting
            val authConn = (URL("http://127.0.0.1:$port/server/status").openConnection() as HttpURLConnection).apply {
                setRequestProperty("Authorization", "Bearer ${key.plaintextKey}")
            }
            assertEquals(200, authConn.responseCode)
            val body = authConn.inputStream.bufferedReader().readText()
            assertTrue(body.contains("\"backend_type\":\"CPU\""))
            authConn.disconnect()
        } finally {
            server.stop()
        }
    }
}
