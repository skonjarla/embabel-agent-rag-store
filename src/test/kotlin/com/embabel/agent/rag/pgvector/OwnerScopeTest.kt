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

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.UUID

class OwnerScopeTest {

    private val a = UUID.fromString("00000000-0000-0000-0000-00000000000a")
    private val b = UUID.fromString("00000000-0000-0000-0000-00000000000b")
    private val c = UUID.fromString("00000000-0000-0000-0000-00000000000c")

    @Test
    fun `single scope reads and writes one owner`() {
        val scope = OwnerScope.single(a)
        assertEquals(a, scope.writeOwner)
        assertEquals(setOf(a), scope.readableOwners)
    }

    @Test
    fun `readable owners must not be empty`() {
        assertThrows<IllegalArgumentException> { OwnerScope(a, emptySet()) }
    }

    @Test
    fun `write owner must be readable`() {
        assertThrows<IllegalArgumentException> { OwnerScope(a, setOf(b)) }
    }

    @Test
    fun `array literal is sorted and stable`() {
        assertEquals("{$a,$b}", OwnerScope(b, setOf(b, a)).readableOwnersLiteral())
    }

    @Test
    fun `equal scopes are equal`() {
        assertEquals(OwnerScope(a, setOf(a, b)), OwnerScope(a, setOf(b, a)))
    }

    @Test
    fun `narrowing to fewer readable owners keeps the write owner`() {
        val wide = OwnerScope(a, setOf(a, b, c))
        val narrowed = wide.narrowTo(setOf(a, b))
        assertEquals(a, narrowed.writeOwner)
        assertEquals(setOf(a, b), narrowed.readableOwners)
        assertTrue(narrowed.isWithin(wide))
        assertFalse(wide.isWithin(narrowed))
    }

    @Test
    fun `narrowing to the same owners returns the same scope`() {
        val scope = OwnerScope(a, setOf(a, b))
        assertSame(scope, scope.narrowTo(b, a))
    }

    @Test
    fun `narrowToWriteOwner reads only the write owner`() {
        assertEquals(OwnerScope.single(a), OwnerScope(a, setOf(a, b)).narrowToWriteOwner())
    }

    @Test
    fun `narrowing never widens and reports only the allowed owners`() {
        val narrowed = OwnerScope(a, setOf(a, b, c)).narrowTo(setOf(a, b))
        val violation = assertThrows<OwnerScopeViolationException> { narrowed.narrowTo(setOf(a, c)) }
        assertEquals(setOf(a, b), violation.allowedOwners, "must not reveal owners it was narrowed from")
        assertEquals(setOf(c), violation.refusedOwners)
    }

    @Test
    fun `narrowing cannot drop the write owner`() {
        val violation = assertThrows<OwnerScopeViolationException> { OwnerScope(a, setOf(a, b)).narrowTo(setOf(b)) }
        assertEquals(setOf(a), violation.refusedOwners)
    }

    @Test
    fun `narrowing to nothing is rejected`() {
        assertThrows<IllegalArgumentException> { OwnerScope.single(a).narrowTo(emptySet()) }
    }

    @Test
    fun `the readable set is a defensive copy`() {
        val owners = mutableSetOf(a, b)
        val scope = OwnerScope(a, owners)
        owners.add(c)
        assertEquals(setOf(a, b), scope.readableOwners)
    }
}
