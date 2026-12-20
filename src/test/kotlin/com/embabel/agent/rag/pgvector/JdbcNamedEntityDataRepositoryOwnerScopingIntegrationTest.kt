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

import com.embabel.agent.core.DataDictionary
import com.embabel.agent.filter.PropertyFilter
import com.embabel.agent.rag.model.RelationshipDirection
import com.embabel.agent.rag.model.SimpleNamedEntityData
import com.embabel.agent.rag.service.RelationshipData
import com.embabel.agent.rag.service.RetrievableIdentifier
import com.embabel.common.core.types.TextSimilaritySearchRequest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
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
 * Owner isolation for [JdbcNamedEntityDataRepository] with owner scoping enabled.
 */
@Testcontainers(disabledWithoutDocker = true)
class JdbcNamedEntityDataRepositoryOwnerScopingIntegrationTest {

    companion object {
        @Container
        @JvmStatic
        val postgres: PostgreSQLContainer<*> = PostgreSQLContainer(
            DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres")
        ).withDatabaseName("testdb").withUsername("test").withPassword("test")

        private val A: UUID = UUID.fromString("00000000-0000-0000-0000-00000000000a")
        private val B: UUID = UUID.fromString("00000000-0000-0000-0000-00000000000b")
    }

    private lateinit var jdbcClient: JdbcClient
    private lateinit var repo: JdbcNamedEntityDataRepository
    private lateinit var asA: JdbcNamedEntityDataRepository
    private lateinit var asB: JdbcNamedEntityDataRepository

    @BeforeEach
    fun setUp() {
        jdbcClient = JdbcClient.create(DriverManagerDataSource(postgres.jdbcUrl, postgres.username, postgres.password))
        repo = JdbcNamedEntityDataRepository.builder()
            .withJdbcClient(jdbcClient)
            .withDataDictionary(DataDictionary.fromClasses("test"))
            .withEmbeddingService(HashingEmbeddingService())
            .withTableName("owned_entities")
            .withRelationshipTableName("owned_entity_relationships")
            .withOwnerScoping()
            .build()
        asA = repo.forOwner(OwnerScope.single(A))
        asB = repo.forOwner(OwnerScope.single(B))

        for ((view, marker) in listOf(asA to "alpha", asB to "bravo")) {
            view.save(entity("p-1", "Ada $marker", marker))
            view.save(entity("p-2", "Grace $marker", marker))
            view.createRelationship(
                RetrievableIdentifier("p-1", "Person"), RetrievableIdentifier("p-2", "Person"),
                RelationshipData("KNOWS", emptyMap())
            )
        }
    }

    @AfterEach
    fun tearDown() {
        jdbcClient.sql("DROP TABLE IF EXISTS owned_entity_relationships CASCADE").update()
        jdbcClient.sql("DROP TABLE IF EXISTS owned_entities CASCADE").update()
    }

    private fun entity(id: String, name: String, marker: String) = SimpleNamedEntityData(
        id = id, name = name, description = "person $marker", uri = null, labels = setOf("Person"),
        properties = mapOf("marker" to marker), metadata = mapOf("marker" to marker),
    )

    private fun request(q: String) = TextSimilaritySearchRequest(query = q, topK = 20, similarityThreshold = 0.0)

    @Test
    fun `same id coexists per owner and saves do not cross owners`() {
        assertEquals("Ada alpha", asA.findById("p-1")!!.name)
        assertEquals("Ada bravo", asB.findById("p-1")!!.name)
        asA.save(entity("p-1", "Ada renamed", "alpha"))
        assertEquals("Ada bravo", asB.findById("p-1")!!.name)
    }

    @Test
    fun `searches and label lookups are scoped`() {
        assertTrue(asA.findByLabel("Person").all { it.name.endsWith("alpha") })
        assertEquals(2, asA.findByLabel("Person").size)
        assertTrue(asA.textSearch(request("ada"), null, null).all { it.match.name.endsWith("alpha") })
        assertTrue(asA.vectorSearch(request("Ada"), null, null).all { it.match.name.endsWith("alpha") })
        val either = PropertyFilter.Or(listOf(PropertyFilter.Eq("marker", "none"), PropertyFilter.Eq("marker", "bravo")))
        assertTrue(asA.vectorSearch(request("Ada"), either, null).isEmpty(), "OR filter escaped the owner condition")
        assertTrue(asA.textSearch(request("ada"), either, null).isEmpty(), "OR filter escaped the owner condition")
    }

    @Test
    fun `relationships are scoped`() {
        val related = asA.findRelated(RetrievableIdentifier("p-1", "Person"), "KNOWS", RelationshipDirection.OUTGOING)
        assertEquals(listOf("Grace alpha"), related.map { it.name })
    }

    @Test
    fun `delete is confined to the write owner`() {
        assertTrue(asA.delete("p-1"))
        assertNull(asA.findById("p-1"))
        assertEquals("Ada bravo", asB.findById("p-1")!!.name)
        // B's relationship survives A's cascade
        assertEquals(
            1, asB.findRelated(RetrievableIdentifier("p-1", "Person"), "KNOWS", RelationshipDirection.OUTGOING).size
        )
        // A scope that can also read B deletes only the write owner's row
        val shared = repo.forOwner(OwnerScope(A, setOf(A, B)))
        assertTrue(shared.delete("p-2"))
        assertNull(asA.findById("p-2"))
        assertEquals("Grace bravo", asB.findById("p-2")!!.name)
        assertFalse(shared.delete("p-2"), "B's p-2 must not be deletable through A's write owner")
    }

    @Test
    fun `the unscoped repository refuses data operations`() {
        assertThrows<IllegalStateException> { repo.findById("p-1") }
        assertThrows<IllegalStateException> { repo.findByLabel("Person") }
        assertThrows<IllegalStateException> { repo.save(entity("x", "x", "x")) }
        assertThrows<IllegalStateException> { repo.delete("p-1") }
        assertThrows<IllegalStateException> { repo.textSearch(request("ada"), null, null) }
        assertThrows<IllegalStateException> { repo.vectorSearch(request("ada"), null, null) }
    }
}
