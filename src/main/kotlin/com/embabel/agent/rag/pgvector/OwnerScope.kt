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
 * A scope only ever narrows: no method returns a scope with more owners (the narrowing rule follows DICE's
 * `ScopedReadSpec`). The host — whatever authenticates the request — builds the first scope; code it hands the
 * scope to can narrow it with [narrowTo] or [narrowToWriteOwner] but not widen it. This is deliberately not a data
 * class, so there is no `copy()` that could replace the owners.
 *
 * Today callers typically use [single]; the set form exists so that several users sharing one account (or other
 * membership rules) can be supported later without changing the store.
 *
 * @property writeOwner the one owner that writes are attributed to and that deletes are confined to
 * @property readableOwners the owners whose rows reads may return; must contain [writeOwner]
 */
class OwnerScope(
    val writeOwner: UUID,
    readableOwners: Set<UUID>,
) {
    val readableOwners: Set<UUID> = readableOwners.toSet()

    init {
        require(this.readableOwners.isNotEmpty()) { "readableOwners must not be empty" }
        require(writeOwner in this.readableOwners) { "writeOwner must be one of readableOwners" }
    }

    /**
     * Returns a scope that reads only [owners]. Every requested owner must already be readable, and the write owner
     * must stay readable (a scope always reads what it writes).
     *
     * @throws OwnerScopeViolationException if [owners] names an owner this scope cannot read, or omits the write owner
     * @throws IllegalArgumentException if [owners] is empty
     */
    fun narrowTo(owners: Set<UUID>): OwnerScope {
        require(owners.isNotEmpty()) { "owners must not be empty" }
        val outside = owners - readableOwners
        if (outside.isNotEmpty()) {
            throw OwnerScopeViolationException(readableOwners, outside, "not readable in this scope")
        }
        if (writeOwner !in owners) {
            throw OwnerScopeViolationException(readableOwners, setOf(writeOwner), "the write owner must stay readable")
        }
        return if (owners == readableOwners) this else OwnerScope(writeOwner, owners)
    }

    /** Vararg form of [narrowTo]. */
    fun narrowTo(first: UUID, vararg more: UUID): OwnerScope = narrowTo(setOf(first, *more))

    /** Returns a scope that reads and writes only the write owner. */
    fun narrowToWriteOwner(): OwnerScope = narrowTo(setOf(writeOwner))

    /** True when this scope reads exactly the owners [other] reads, or a subset of them, with the same write owner. */
    fun isWithin(other: OwnerScope): Boolean =
        writeOwner == other.writeOwner && other.readableOwners.containsAll(readableOwners)

    /** The readable owners as a PostgreSQL array literal, bound as `CAST(:readableOwners AS uuid[])`. */
    internal fun readableOwnersLiteral(): String =
        readableOwners.sorted().joinToString(",", "{", "}")

    override fun equals(other: Any?): Boolean =
        this === other || (other is OwnerScope && writeOwner == other.writeOwner && readableOwners == other.readableOwners)

    override fun hashCode(): Int = 31 * writeOwner.hashCode() + readableOwners.hashCode()

    override fun toString(): String = "OwnerScope(writeOwner=$writeOwner, readableOwners=${readableOwners.sorted()})"

    companion object {
        /** A scope that reads and writes exactly one owner. */
        @JvmStatic
        fun single(owner: UUID): OwnerScope = OwnerScope(owner, setOf(owner))
    }
}

/**
 * Thrown when code tries to widen an [OwnerScope]. It reports the owners the scope allows and the owners that were
 * refused — never anything the scope was narrowed from.
 */
class OwnerScopeViolationException(
    val allowedOwners: Set<UUID>,
    val refusedOwners: Set<UUID>,
    reason: String,
) : IllegalArgumentException(
    "Owner scope violation ($reason): refused ${refusedOwners.sorted()}, allowed ${allowedOwners.sorted()}"
)
