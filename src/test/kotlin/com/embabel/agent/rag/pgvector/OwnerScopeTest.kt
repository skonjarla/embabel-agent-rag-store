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
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.UUID

class OwnerScopeTest {

    private val a = UUID.fromString("00000000-0000-0000-0000-00000000000a")
    private val b = UUID.fromString("00000000-0000-0000-0000-00000000000b")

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
}
