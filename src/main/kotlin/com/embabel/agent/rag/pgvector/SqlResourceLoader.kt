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

import org.slf4j.LoggerFactory
import org.springframework.core.io.ClassPathResource
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap

/**
 * Loads and processes SQL templates from classpath resources.
 *
 * SQL templates can contain placeholders that are replaced at runtime:
 * - `{table}` - replaced with the content element table name
 * - `{embeddingDimension}` - replaced with the embedding dimension
 *
 * Owner placeholders (see [OwnerScope]); each renders to a no-op when owner scoping is off:
 * - `{ownerPredicate}` / `{ownerPredicate:alias}` - rows readable by the bound scope
 *   (`owner_id = ANY(CAST(:readableOwners AS uuid[]))`), or `TRUE`
 * - `{writeOwnerPredicate}` / `{writeOwnerPredicate:alias}` - rows of the write owner (`owner_id = :writeOwner`),
 *   or `TRUE`
 * - `{ownerColumn}` / `{ownerValue}` - the `owner_id, ` column and `:writeOwner, ` value prefixes for INSERTs
 * - `{ownerColumnDef}` - the `owner_id UUID NOT NULL,` column definition for CREATE TABLE
 * - `{keyColumns}` - the primary key / conflict target: `owner_id, id` or `id`
 * - `{sameOwner:a:b}` - ` AND a.owner_id = b.owner_id` for self-joins, or nothing
 *
 * SQL files are loaded from `sql/` directory on the classpath. Loaded templates are cached process-wide (keyed by
 * table, dimension and scoping), so short-lived owner-scoped store views do not re-read resources.
 *
 * @property tableName The table name to substitute for `{table}` placeholders
 * @property embeddingDimension The embedding dimension to substitute
 * @property ownerScoping Whether owner placeholders render owner conditions
 */
class SqlResourceLoader @JvmOverloads constructor(
    private val tableName: String,
    private val embeddingDimension: Int,
    private val ownerScoping: Boolean = false,
) {
    private val logger = LoggerFactory.getLogger(SqlResourceLoader::class.java)

    /**
     * Loads a SQL template from the classpath and substitutes placeholders.
     *
     * @param name The SQL resource name (without `.sql` extension)
     * @return The processed SQL with placeholders replaced
     * @throws IllegalArgumentException if the resource cannot be found
     */
    fun load(name: String): String {
        return cache.getOrPut("$tableName|$embeddingDimension|$ownerScoping|$name") {
            val resourcePath = "sql/$name.sql"
            logger.debug("Loading SQL resource: {}", resourcePath)

            val resource = ClassPathResource(resourcePath)
            if (!resource.exists()) {
                throw IllegalArgumentException("SQL resource not found: $resourcePath")
            }

            val sql = resource.inputStream.use { inputStream ->
                String(inputStream.readAllBytes(), StandardCharsets.UTF_8)
            }

            processTemplate(sql)
        }
    }

    /**
     * Loads a SQL template and allows additional runtime substitutions.
     *
     * @param name The SQL resource name (without `.sql` extension)
     * @param substitutions Additional key-value pairs for substitution
     * @return The processed SQL with all placeholders replaced
     */
    fun load(name: String, substitutions: Map<String, String>): String {
        val baseSql = load(name)
        return substitutions.entries.fold(baseSql) { sql, (key, value) ->
            sql.replace("{$key}", value)
        }
    }

    /** The read-side owner condition for inline SQL, optionally qualified with a table alias. */
    fun ownerPredicate(alias: String? = null): String =
        if (ownerScoping) "${qualify(alias)}owner_id = ANY(CAST(:$READABLE_OWNERS_PARAM AS uuid[]))" else "TRUE"

    /** The write-side owner condition for inline SQL, optionally qualified with a table alias. */
    fun writeOwnerPredicate(alias: String? = null): String =
        if (ownerScoping) "${qualify(alias)}owner_id = :$WRITE_OWNER_PARAM" else "TRUE"

    private fun qualify(alias: String?) = if (alias.isNullOrBlank()) "" else "$alias."

    /**
     * Processes a SQL template string, replacing standard placeholders.
     */
    private fun processTemplate(sql: String): String {
        val withOwner = OWNER_PREDICATE.replace(sql) { m ->
            val alias = m.groupValues[2].ifBlank { null }
            if (m.groupValues[1] == "writeOwnerPredicate") writeOwnerPredicate(alias) else ownerPredicate(alias)
        }
        val withJoins = SAME_OWNER.replace(withOwner) { m ->
            if (ownerScoping) " AND ${m.groupValues[1]}.owner_id = ${m.groupValues[2]}.owner_id" else ""
        }
        return withJoins
            .replace("{ownerColumnDef}", if (ownerScoping) "owner_id UUID NOT NULL," else "")
            .replace("{ownerColumn}", if (ownerScoping) "owner_id, " else "")
            .replace("{ownerValue}", if (ownerScoping) ":$WRITE_OWNER_PARAM, " else "")
            .replace("{keyColumns}", if (ownerScoping) "owner_id, id" else "id")
            .replace("{table}", tableName)
            .replace("{embeddingDimension}", embeddingDimension.toString())
    }

    /**
     * Clears the SQL cache. Useful for testing.
     */
    fun clearCache() {
        cache.clear()
    }

    companion object {
        /** Named parameter carrying the readable owners as a PostgreSQL uuid array literal. */
        const val READABLE_OWNERS_PARAM = "readableOwners"

        /** Named parameter carrying the write owner. */
        const val WRITE_OWNER_PARAM = "writeOwner"

        private val OWNER_PREDICATE = Regex("""\{(ownerPredicate|writeOwnerPredicate)(?::(\w+))?}""")

        private val SAME_OWNER = Regex("""\{sameOwner:(\w+):(\w+)}""")

        private val cache = ConcurrentHashMap<String, String>()

        /**
         * Creates a SQL resource loader for the given properties.
         */
        @JvmStatic
        fun forProperties(properties: PgVectorStoreProperties): SqlResourceLoader {
            return SqlResourceLoader(
                tableName = properties.contentElementTable,
                embeddingDimension = properties.embeddingDimension,
                ownerScoping = properties.ownerScoping,
            )
        }
    }
}
