package org.teenpatti.server.infrastructure.persistence.mongo

import com.fasterxml.jackson.databind.ObjectMapper
import com.mongodb.client.MongoClient
import com.mongodb.client.MongoCollection
import com.mongodb.client.model.Filters
import com.mongodb.client.model.IndexOptions
import com.mongodb.client.model.Projections
import com.mongodb.client.model.Sorts
import org.bson.Document
import org.bson.conversions.Bson
import org.springframework.stereotype.Component
import org.teenpatti.server.config.AppEnvironment
import org.teenpatti.server.game.RoundHistoryEntry
import org.teenpatti.server.infrastructure.persistence.RoundHistoryRepository
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Date
import java.util.concurrent.TimeUnit

@Component
internal class MongoRoundHistoryRepository(
    mongoClient: MongoClient,
    private val objectMapper: ObjectMapper,
    env: AppEnvironment,
) : RoundHistoryRepository {
    private val collection: MongoCollection<Document> = mongoClient.getDatabase(env.mongoDbName).getCollection("round_history")

    init {
        collection.createIndex(Document("aggregateType", 1).append("aggregateId", 1).append("settledAt", -1))
        collection.createIndex(Document("participants.id", 1).append("settledAt", -1))
        collection.createIndex(Document("variantId", 1).append("participants.id", 1).append("settledAt", -1))
        collection.createIndex(Document("aggregateId", 1).append("participants.id", 1).append("settledAt", -1))
        // Automatically delete round history documents 7 days after settlement.
        collection.createIndex(Document("expiresAt", 1), IndexOptions().expireAfter(0L, TimeUnit.SECONDS))
    }

    override fun appendRound(entry: RoundHistoryEntry) {
        if (collection.find(Filters.eq("_id", entry.id)).first() != null) {
            return
        }
        @Suppress("UNCHECKED_CAST")
        val payload = objectMapper.convertValue(entry, Map::class.java) as MutableMap<String, Any?>
        payload["_id"] = entry.id
        payload.remove("id")
        val baseInstant = parseInstantOrNow(entry.settledAt ?: entry.startedAt)
        payload["expiresAt"] = Date.from(baseInstant.plus(HISTORY_RETENTION_DAYS, ChronoUnit.DAYS))
        collection.insertOne(Document(payload))
    }

    override fun loadRoundsForAggregate(aggregateType: String, aggregateId: String, limit: Int): List<RoundHistoryEntry> {
        val find =
            collection
                .find(Filters.and(Filters.eq("aggregateType", aggregateType), Filters.eq("aggregateId", aggregateId)))
                .let { if (limit > 0) it.limit(limit) else it }
        return find.map { document -> decode(document) }.into(mutableListOf())
    }

    override fun listRecentRoundsForParticipants(
        participantIds: List<String>,
        offset: Int,
        limit: Int,
        variantId: String?,
        sinceIso: String?,
    ): List<RoundHistoryEntry> {
        if (participantIds.isEmpty()) {
            return emptyList()
        }
        val filters = mutableListOf<Bson>(Filters.`in`("participants.id", participantIds))
        val normalizedVariant = variantId?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
        if (normalizedVariant != null) {
            filters.add(Filters.eq("variantId", normalizedVariant))
        }
        if (!sinceIso.isNullOrBlank()) {
            filters.add(Filters.gte("settledAt", sinceIso))
        }
        val query =
            collection
                .find(Filters.and(filters))
                .sort(Sorts.descending("settledAt"))
                .skip(offset.coerceAtLeast(0))
                .let { if (limit > 0) it.limit(limit) else it }
        return query.map { document -> decode(document) }.into(mutableListOf())
    }

    override fun listRoundIdsForParticipantsAndVariant(
        participantIds: List<String>,
        variantId: String,
        sinceIso: String?,
    ): Set<String> {
        if (participantIds.isEmpty() || variantId.isBlank()) {
            return emptySet()
        }
        val filters =
            mutableListOf<Bson>(
                Filters.`in`("participants.id", participantIds),
                Filters.eq("variantId", variantId.trim().lowercase()),
            )
        if (!sinceIso.isNullOrBlank()) {
            filters.add(Filters.gte("settledAt", sinceIso))
        }
        val ids = linkedSetOf<String>()
        collection
            .find(Filters.and(filters))
            .projection(Projections.include("_id"))
            .forEach { doc ->
                val id = doc.get("_id")?.toString()
                if (!id.isNullOrBlank()) {
                    ids.add(id)
                }
            }
        return ids
    }

    private fun decode(document: Document): RoundHistoryEntry {
        val source = document.toMutableMap()
        source["id"] = source.remove("_id") as Any
        source.remove("expiresAt")
        return objectMapper.convertValue(source, RoundHistoryEntry::class.java)
    }

    private fun parseInstantOrNow(raw: String?): Instant =
        raw?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: Instant.now()

    private companion object {
        const val HISTORY_RETENTION_DAYS = 7L
    }
}
