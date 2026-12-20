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

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.core.io.support.PathMatchingResourcePatternResolver

class SqlResourceLoaderOwnerTest {

    private val scoped = SqlResourceLoader("t_owner_test", 8, ownerScoping = true)
    private val unscoped = SqlResourceLoader("t_owner_test", 8, ownerScoping = false)

    private fun allTemplates(): List<String> =
        PathMatchingResourcePatternResolver().getResources("classpath*:sql/**/*.sql")
            .map { it.url.path.substringAfter("/sql/").removeSuffix(".sql") }

    @Test
    fun `no placeholder survives rendering in either mode`() {
        val leftover = Regex("""\{(owner\w*|writeOwner\w*|keyColumns|sameOwner[^}]*)}""")
        for (name in allTemplates()) {
            assertFalse(leftover.containsMatchIn(scoped.load(name)), "scoped $name")
            assertFalse(leftover.containsMatchIn(unscoped.load(name)), "unscoped $name")
        }
    }

    @Test
    fun `unscoped rendering never mentions owner_id`() {
        val ownerOnly = setOf("ddl/create-index-owner", "entities/create-entity-owner-index")
        for (name in allTemplates().filterNot { it in ownerOnly }) {
            assertFalse(unscoped.load(name).contains("owner_id"), name)
        }
    }

    @Test
    fun `every content query and operation is owner-bound when scoped`() {
        val entityData = setOf(
            "entities/save-entity", "entities/find-entity-by-id", "entities/find-entities-by-label",
            "entities/vector-search-entities", "entities/find-related", "entities/create-relationship",
            "entities/merge-relationship",
        )
        val dataTemplates = allTemplates().filter {
            it.startsWith("queries/") || it.startsWith("operations/") || it in entityData
        }
        assertTrue(dataTemplates.size >= 26, "found ${dataTemplates.size}")
        for (name in dataTemplates) {
            val sql = scoped.load(name)
            assertTrue(
                sql.contains("owner_id = ANY(CAST(:readableOwners AS uuid[]))") ||
                    sql.contains("owner_id = :writeOwner") ||
                    sql.contains(":writeOwner, "),
                "$name is not owner-bound:\n$sql"
            )
        }
    }

    @Test
    fun `scoped inserts conflict on owner and id`() {
        for (name in listOf(
            "operations/save-element", "operations/save-document-with-content",
            "operations/upsert-chunk-with-embedding", "operations/upsert-chunk-without-embedding",
        )) {
            assertTrue(scoped.load(name).contains("ON CONFLICT (owner_id, id)"), name)
            assertTrue(unscoped.load(name).contains("ON CONFLICT (id)"), name)
        }
    }

    @Test
    fun `aliases qualify owner predicates`() {
        assertTrue(scoped.load("queries/hybrid-search").contains("dc.owner_id = ANY("))
        assertTrue(scoped.load("queries/hybrid-search").contains("AND f.owner_id = dc.owner_id"))
        assertTrue(scoped.load("operations/delete-root-and-descendants").contains("ce.owner_id = :writeOwner"))
    }
}
