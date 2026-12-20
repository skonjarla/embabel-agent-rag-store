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

import java.util.UUID

/**
 * The owners a store view may touch.
 *
 * When a store is built with owner scoping enabled, every row carries an `owner_id`, and the store can only be used
 * through a view bound to an [OwnerScope] (see [PgVectorStore.forOwner]). The scope is a required part of every
 * statement the store issues — it is never part of the caller-composable metadata filter, so no filter can widen it.
 *
 * - Reads (search, find, exists) see rows whose owner is in [readableOwners].
 * - Writes (save, upsert, delete) go to, and only touch, rows of [writeOwner].
 *
 * Today callers typically use [single]; the set form exists so that several users sharing one account (or other
 * membership rules) can be supported later without changing the store.
 *
 * @property writeOwner the one owner that writes are attributed to and that deletes are confined to
 * @property readableOwners the owners whose rows reads may return; must contain [writeOwner]
 */
data class OwnerScope(
    val writeOwner: UUID,
    val readableOwners: Set<UUID>,
) {
    init {
        require(readableOwners.isNotEmpty()) { "readableOwners must not be empty" }
        require(writeOwner in readableOwners) { "writeOwner must be one of readableOwners" }
    }

    /** The readable owners as a PostgreSQL array literal, bound as `CAST(:readableOwners AS uuid[])`. */
    internal fun readableOwnersLiteral(): String =
        readableOwners.sorted().joinToString(",", "{", "}")

    companion object {
        /** A scope that reads and writes exactly one owner. */
        @JvmStatic
        fun single(owner: UUID): OwnerScope = OwnerScope(owner, setOf(owner))
    }
}
