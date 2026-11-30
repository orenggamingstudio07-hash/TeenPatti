package org.teenpatti.server.infrastructure.persistence.mongo

import com.fasterxml.jackson.databind.ObjectMapper
import com.mongodb.client.MongoClient
import com.mongodb.client.MongoCollection
import com.mongodb.client.model.Filters
import com.mongodb.client.model.ReplaceOptions
import org.bson.Document
import org.springframework.stereotype.Component
import org.teenpatti.server.config.AppEnvironment
import org.teenpatti.server.tournament.TournamentRepository
import org.teenpatti.server.tournament.TournamentState

@Component
internal class MongoTournamentRepository(
    mongoClient: MongoClient,
    private val objectMapper: ObjectMapper,
    env: AppEnvironment,
) : TournamentRepository {
    private val collection: MongoCollection<Document> =
        mongoClient.getDatabase(env.mongoDbName).getCollection("tournaments")

    init {
        collection.createIndex(Document("createdAt", -1))
        collection.createIndex(Document("status", 1))
        collection.createIndex(Document("variantId", 1))
    }

    override fun loadTournament(tournamentId: String): TournamentState? {
        val document = collection.find(Filters.eq("_id", tournamentId)).first() ?: return null
        return decodeTournament(document)
    }

    override fun saveTournament(state: TournamentState): TournamentState {
        val next = objectMapper.convertValue(state, TournamentState::class.java)
        next.version = state.version + 1
        collection.replaceOne(
            Filters.eq("_id", state.id),
            encodeTournament(next),
            ReplaceOptions().upsert(true),
        )
        return next
    }

    override fun deleteTournament(tournamentId: String): Boolean =
        collection.deleteOne(Filters.eq("_id", tournamentId)).deletedCount > 0

    override fun listTournaments(): List<TournamentState> =
        collection.find()
            .sort(Document("createdAt", -1))
            .map { decodeTournament(it) }
            .into(mutableListOf())

    private fun decodeTournament(document: Document): TournamentState {
        val source = PersistenceSupport.normalizeDocument(document).toMutableMap()
        source["id"] = source.remove("_id") as Any
        return objectMapper.convertValue(source, TournamentState::class.java)
    }

    @Suppress("UNCHECKED_CAST")
    private fun encodeTournament(state: TournamentState): Document {
        val payload = objectMapper.convertValue(state, Map::class.java) as MutableMap<String, Any?>
        payload["_id"] = state.id
        payload.remove("id")
        return PersistenceSupport.toDocument(payload as Map<String, Any?>)
    }
}
