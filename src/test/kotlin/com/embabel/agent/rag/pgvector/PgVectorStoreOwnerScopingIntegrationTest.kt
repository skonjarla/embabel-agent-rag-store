/*
 * Copyright 2024-2026 Embabel Pty Ltd.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.embabel.agent.rag.pgvector

import com.embabel.agent.filter.PropertyFilter
import com.embabel.agent.rag.model.Chunk
import com.embabel.common.core.types.TextSimilaritySearchRequest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.utility.DockerImageName
import java.util.UUID

/**
 * Owner isolation for [PgVectorStore] with owner scoping enabled: owners A and B index the same ids with different
 * content, and every read, write and delete through A's view must leave B invisible and untouched.
 */
@Testcontainers(disabledWithoutDocker = true)
class PgVectorStoreOwnerScopingIntegrationTest {

    companion object {
        @Container
        @JvmStatic
        val postgres: PostgreSQLContainer<*> = PostgreSQLContainer(
            DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres")
        ).withDatabaseName("testdb").withUsername("test").withPassword("test")

        private const val TABLE = "owned_elements"
        private val A: UUID = UUID.fromString("00000000-0000-0000-0000-00000000000a")
        private val B: UUID = UUID.fromString("00000000-0000-0000-0000-00000000000b")
    }

    private lateinit var jdbcClient: JdbcClient
    private lateinit var store: PgVectorStore
    private lateinit var asA: PgVectorStore
    private lateinit var asB: PgVectorStore

    @BeforeEach
    fun setUp() {
        jdbcClient = JdbcClient.create(DriverManagerDataSource(postgres.jdbcUrl, postgres.username, postgres.password))
        store = PgVectorStore.builder()
            .withJdbcClient(jdbcClient)
            .withContentElementTable(TABLE)
            .withEmbeddingService(HashingEmbeddingService())
            .withOwnerScoping()
            .withCreateVectorIndex(false)
            .build()
        asA = store.forOwner(OwnerScope.single(A))
        asB = store.forOwner(OwnerScope.single(B))

        // Same ids, different content and metadata per owner
        seed(asA, "alpha", kind = "photo")
        seed(asB, "bravo", kind = "photo")
    }

    @AfterEach
    fun tearDown() {
        jdbcClient.sql("DROP TABLE IF EXISTS $TABLE CASCADE").update()
    }

    /** One document root with two chunks; ids are shared across owners, the marker word is not. */
    private fun seed(view: PgVectorStore, marker: String, kind: String) {
        view.save(GenericContentElement("doc-1", "file://shared.md", setOf("Document"), mapOf("title" to "Shared")))
        view.onNewRetrievables(
            listOf(
                chunk("chunk-1", "sunset over the harbour $marker", kind),
                chunk("chunk-2", "receipt with total due $marker", kind),
            )
        )
    }

    private fun chunk(id: String, text: String, kind: String) =
        Chunk.create(id = id, text = text, urtext = text, parentId = "doc-1", metadata = mapOf("kind" to kind))

    private fun request(query: String) = TextSimilaritySearchRequest(query = query, topK = 20, similarityThreshold = 0.0)

    private fun texts(results: List<com.embabel.common.core.types.SimilarityResult<Chunk>>) = results.map { it.match.text }

    private fun assertOnly(marker: String, found: List<String>, what: String) {
        assertTrue(found.isNotEmpty(), "$what returned nothing")
        assertTrue(found.all { it.endsWith(marker) }, "$what leaked another owner's rows: $found")
    }

    // --- schema -----------------------------------------------------------------------------------------------

    @Test
    fun `provision creates owner column, composite key and owner index, and no vector index`() {
        val nullable = jdbcClient.sql(
            "SELECT is_nullable FROM information_schema.columns WHERE table_name = '$TABLE' AND column_name = 'owner_id'"
        ).query(String::class.java).single()
        assertEquals("NO", nullable)

        val keyColumns = jdbcClient.sql(
            """
            SELECT a.attname FROM pg_index i
            JOIN pg_attribute a ON a.attrelid = i.indrelid AND a.attnum = ANY(i.indkey)
            WHERE i.indrelid = '$TABLE'::regclass AND i.indisprimary
            """.trimIndent()
        ).query(String::class.java).list().toSet()
        assertEquals(setOf("owner_id", "id"), keyColumns)

        val indexes = jdbcClient.sql("SELECT indexname FROM pg_indexes WHERE tablename = '$TABLE'")
            .query(String::class.java).list()
        assertTrue("idx_${TABLE}_owner" in indexes, "owner index missing: $indexes")
        assertFalse("idx_${TABLE}_embedding" in indexes, "vector index should not exist: $indexes")
    }

    // --- writes -----------------------------------------------------------------------------------------------

    @Test
    fun `same id coexists per owner and an upsert by A never touches B`() {
        assertEquals(2, jdbcClient.sql("SELECT COUNT(*) FROM $TABLE WHERE id = 'chunk-1'").query(Int::class.java).single())

        asA.onNewRetrievables(listOf(chunk("chunk-1", "rewritten alpha", "photo")))

        assertEquals("rewritten alpha", (asA.findById("chunk-1") as Chunk).text)
        assertEquals("sunset over the harbour bravo", (asB.findById("chunk-1") as Chunk).text)
    }

    @Test
    fun `rows are written with the write owner`() {
        val owners = jdbcClient.sql("SELECT DISTINCT owner_id FROM $TABLE").query(UUID::class.java).list().toSet()
        assertEquals(setOf(A, B), owners)
    }

    // --- reads ------------------------------------------------------------------------------------------------

    @Test
    fun `every search returns only the readable owner's rows`() {
        assertOnly("alpha", texts(asA.vectorSearch(request("sunset harbour"), Chunk::class.java)), "vectorSearch")
        assertOnly("alpha", texts(asA.textSearch(request("receipt"), Chunk::class.java)), "textSearch")
        assertOnly("alpha", texts(asA.hybridSearch(request("receipt total"), Chunk::class.java)), "hybridSearch")
        assertOnly("alpha", texts(asA.fuzzySearch(request("harbor"), Chunk::class.java)), "fuzzySearch")
        val photo = PropertyFilter.Eq("kind", "photo")
        assertOnly(
            "alpha", texts(asA.vectorSearchWithFilter(request("sunset"), Chunk::class.java, photo, null)),
            "vectorSearchWithFilter"
        )
        assertOnly(
            "alpha", texts(asA.textSearchWithFilter(request("receipt"), Chunk::class.java, photo, null)),
            "textSearchWithFilter"
        )
        assertOnly("bravo", texts(asB.textSearch(request("receipt"), Chunk::class.java)), "textSearch as B")
    }

    @Test
    fun `a top-level OR filter cannot escape the owner condition`() {
        // B has rows matching the second alternative; before the fix this rendered `base AND (a) OR (b)`
        val either = PropertyFilter.Or(listOf(PropertyFilter.Eq("kind", "nothing"), PropertyFilter.Eq("kind", "photo")))
        val vector = texts(asA.vectorSearchWithFilter(request("sunset"), Chunk::class.java, either, null))
        val text = texts(asA.textSearchWithFilter(request("receipt"), Chunk::class.java, either, null))
        assertOnly("alpha", vector, "vectorSearchWithFilter(OR)")
        assertOnly("alpha", text, "textSearchWithFilter(OR)")
    }

    @Test
    fun `finders are scoped`() {
        assertTrue((asA.findById("chunk-2") as Chunk).text.endsWith("alpha"))
        assertOnly("alpha", asA.findAllChunksById(listOf("chunk-1", "chunk-2")).map { it.text }, "findAllChunksById")
        assertOnly("alpha", asA.findAll(Chunk::class.java).map { it.text }, "findAll")
        assertNotNull(asA.findContentRootByUri("file://shared.md"))
        assertTrue(asA.existsRootWithUri("file://shared.md"))

        val onlyB = store.forOwner(OwnerScope.single(B))
        onlyB.save(GenericContentElement("doc-b", "file://b-only.md", setOf("Document"), emptyMap()))
        assertFalse(asA.existsRootWithUri("file://b-only.md"))
        assertNull(asA.findContentRootByUri("file://b-only.md"))
        assertNull(asA.findById("doc-b"))
    }

    @Test
    fun `raw content is scoped`() {
        val doc = GenericContentElement("raw-1", "file://raw", setOf("Document"), emptyMap())
        asB.saveDocumentWithContent(doc, "bravo-bytes".toByteArray(), "text/plain")
        assertNull(asA.getRawContent("raw-1"))
        assertEquals("bravo-bytes", String(asB.getRawContent("raw-1")!!.rawContent!!))
    }

    @Test
    fun `info counts only readable rows`() {
        assertEquals(2, asA.info().chunkCount)
        assertEquals(4, store.forOwner(OwnerScope(A, setOf(A, B))).info().chunkCount)
        // The unscoped instance reports aggregate counts across owners, never content
        assertEquals(4, store.info().chunkCount)
    }

    // --- deletes ----------------------------------------------------------------------------------------------

    @Test
    fun `deleting A's document leaves B's identical tree intact`() {
        val result = asA.deleteRootAndDescendants("file://shared.md")
        assertEquals(3, result!!.deletedCount)
        assertFalse(asA.existsRootWithUri("file://shared.md"))
        assertTrue(asB.existsRootWithUri("file://shared.md"))
        assertEquals(2, asB.findAllChunksById(listOf("chunk-1", "chunk-2")).count())
    }

    @Test
    fun `deletes are confined to the write owner even when other owners are readable`() {
        asB.save(GenericContentElement("doc-b", "file://b-only.md", setOf("Document"), emptyMap()))
        val shared = store.forOwner(OwnerScope(A, setOf(A, B)))
        assertTrue(shared.existsRootWithUri("file://b-only.md"), "B's root is readable through the shared scope")
        assertNull(shared.deleteRootAndDescendants("file://b-only.md"))
        assertTrue(asB.existsRootWithUri("file://b-only.md"))
    }

    // --- shared reads (future multi-user) ---------------------------------------------------------------------

    @Test
    fun `a scope reading A and B sees both and still writes only to A`() {
        val shared = store.forOwner(OwnerScope(A, setOf(A, B)))
        val found = texts(shared.textSearch(request("receipt"), Chunk::class.java))
        assertEquals(setOf("receipt with total due alpha", "receipt with total due bravo"), found.toSet())

        shared.onNewRetrievables(listOf(chunk("chunk-new", "written through shared scope", "photo")))
        assertNotNull(asA.findById("chunk-new"))
        assertNull(asB.findById("chunk-new"))
    }

    // --- guards -----------------------------------------------------------------------------------------------

    @Test
    fun `the unscoped instance of an owner-scoped store refuses data operations`() {
        val calls: List<Pair<String, () -> Any?>> = listOf(
            "vectorSearch" to { store.vectorSearch(request("x"), Chunk::class.java) },
            "textSearch" to { store.textSearch(request("x"), Chunk::class.java) },
            "hybridSearch" to { store.hybridSearch(request("x"), Chunk::class.java) },
            "fuzzySearch" to { store.fuzzySearch(request("x"), Chunk::class.java) },
            "vectorSearchWithFilter" to { store.vectorSearchWithFilter(request("x"), Chunk::class.java, null, null) },
            "textSearchWithFilter" to { store.textSearchWithFilter(request("x"), Chunk::class.java, null, null) },
            "findById" to { store.findById("chunk-1") },
            "findAllChunksById" to { store.findAllChunksById(listOf("chunk-1")) },
            "findAll" to { store.findAll(Chunk::class.java) },
            "findContentRootByUri" to { store.findContentRootByUri("file://shared.md") },
            "existsRootWithUri" to { store.existsRootWithUri("file://shared.md") },
            "getRawContent" to { store.getRawContent("doc-1") },
            "save" to { store.save(GenericContentElement("x", "x", setOf("Document"), emptyMap())) },
            "onNewRetrievables" to { store.onNewRetrievables(listOf(chunk("x", "x", "photo"))) },
            "deleteRootAndDescendants" to { store.deleteRootAndDescendants("file://shared.md") },
        )
        for ((name, call) in calls) {
            assertThrows<IllegalStateException>(name) { call() }
        }
        assertEquals(4, jdbcClient.sql("SELECT COUNT(*) FROM $TABLE WHERE 'Chunk' = ANY(labels)").query(Int::class.java).single())
    }

    @Test
    fun `forOwner requires a store built with owner scoping`() {
        val plain = PgVectorStore.builder()
            .withJdbcClient(jdbcClient)
            .withContentElementTable("plain_elements")
            .buildWithoutProvision()
        assertThrows<IllegalStateException> { plain.forOwner(OwnerScope.single(A)) }
    }
}
