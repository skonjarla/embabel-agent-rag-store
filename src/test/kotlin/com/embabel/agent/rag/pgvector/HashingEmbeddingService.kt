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

import com.embabel.common.ai.model.EmbeddingService
import com.embabel.common.ai.model.PricingModel
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Deterministic test embedding: a normalized bag of hashed lowercase words. Identical texts get identical vectors and
 * texts sharing words are closer, which is all the owner-scoping tests need (no model, no network).
 */
class HashingEmbeddingService(override val dimensions: Int = 16) : EmbeddingService {

    override val name: String = "hashing-test-embedding"
    override val provider: String = "test"
    override val pricingModel: PricingModel? = null

    override fun embed(text: String): FloatArray {
        val vector = FloatArray(dimensions)
        text.lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotBlank() }.forEach { word ->
            vector[abs(word.hashCode()) % dimensions] += 1f
        }
        val norm = sqrt(vector.sumOf { (it * it).toDouble() }).toFloat()
        if (norm == 0f) vector[0] = 1f else for (i in vector.indices) vector[i] /= norm
        return vector
    }

    override fun embed(texts: List<String>): List<FloatArray> = texts.map { embed(it) }
}
