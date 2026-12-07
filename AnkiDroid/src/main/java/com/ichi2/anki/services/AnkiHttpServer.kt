/*
 * Copyright (c) 2025 Ankitects Pty Ltd
 *
 * This program is free software; you can redistribute it and/or modify it under
 * the terms of the GNU General Public License as published by the Free Software
 * Foundation; either version 3 of the License, or (at your option) any later
 * version.
 *
 * This program is distributed in the hope that it will be useful, but WITHOUT ANY
 * WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A
 * PARTICULAR PURPOSE. See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along with
 * this program.  If not, see .
 */
package com.ichi2.anki.services

import android.util.Log
import com.ichi2.anki.BuildConfig
import com.ichi2.anki.libanki.Collection
import fi.iki.elonen.NanoHTTPD
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class AnkiHttpServer(
    private val collectionGetter: suspend () -> Collection,
    port: Int,
    private val service: AnkiHttpService? = null,
) : NanoHTTPD(port) {
    companion object {
        private const val TAG = "AnkiHttpServer"
    }

    private var isRunning = false
    private var listeningPort = port

    fun startServer() {
        start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
        isRunning = true
        if (BuildConfig.DEBUG) {
            Log.i(TAG, "AnkiDroid HTTP Server started on port $listeningPort")
        }
    }

    fun stopServer() {
        stop()
        isRunning = false
    }

    fun isServerRunning(): Boolean = isRunning

    override fun serve(session: IHTTPSession): Response {
        val uri = session.uri
        val method = session.method

        if (BuildConfig.DEBUG) {
            Log.d(TAG, "Request: $method $uri")
        }

        return try {
            when {
                uri == "/findCards" && method == Method.POST -> {
                    handleFindCards(session)
                }

                uri == "/cardsInfo" && method == Method.POST -> {
                    handleCardsInfo(session)
                }

                uri == "/recentlyReviewedCards" && method == Method.POST -> {
                    handleRecentlyReviewedCards(session)
                }

                uri == "/health" && method == Method.GET -> {
                    handleHealth()
                }

                else -> {
                    newFixedLengthResponse(
                        Response.Status.NOT_FOUND,
                        "application/json",
                        JSONObject().put("error", "Endpoint not found").toString(),
                    )
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error handling request", e)
            newFixedLengthResponse(
                Response.Status.INTERNAL_ERROR,
                "application/json",
                JSONObject().put("error", e.message ?: "Unknown error").toString(),
            )
        }
    }

    private fun handleFindCards(session: IHTTPSession): Response =
        runBlocking {
            val files = mutableMapOf<String, String>()
            session.parseBody(files)
            val body = files["postData"] ?: ""
            val json = JSONObject(body)
            val query = json.getString("query")

            val col = collectionGetter()
            val cardIds = col.findCards(query)

            if (BuildConfig.DEBUG) {
                Log.d(TAG, "Found ${cardIds.size} cards matching query: $query")
            }

            // Update notification
            service?.updateNotificationWithApiCall(
                "/findCards",
                "${cardIds.size} cards found",
            )

            val response =
                JSONObject().apply {
                    put("result", JSONArray(cardIds.toList()))
                    put("timestamp", currentTimeMillis())
                    put("error", JSONObject.NULL)
                }

            newFixedLengthResponse(
                Response.Status.OK,
                "application/json",
                response.toString(),
            )
        }

    private fun handleCardsInfo(session: IHTTPSession): Response =
        runBlocking {
            val files = mutableMapOf<String, String>()
            session.parseBody(files)
            val body = files["postData"] ?: ""
            val json = JSONObject(body)
            val cardIds = json.getJSONArray("cards")

            val col = collectionGetter()
            val cardsInfo = JSONArray()

            for (i in 0 until cardIds.length()) {
                val cardId = cardIds.getLong(i)
                val card = col.getCard(cardId)
                val note = card.note(col)

                cardsInfo.put(
                    JSONObject().apply {
                        put("cardId", cardId)
                        put(
                            "fields",
                            JSONObject(
                                note.fields
                                    .mapIndexed { index, value ->
                                        note.notetype.fields[index].name to value
                                    }.toMap(),
                            ),
                        )
                        put("modelName", note.notetype.name)
                        put("deckName", col.decks.name(card.did))
                    },
                )
            }

            // Update notification
            service?.updateNotificationWithApiCall(
                "/cardsInfo",
                "${cardIds.length()} cards info",
            )

            val response =
                JSONObject().apply {
                    put("result", cardsInfo)
                    put("timestamp", currentTimeMillis())
                    put("error", JSONObject.NULL)
                }

            newFixedLengthResponse(
                Response.Status.OK,
                "application/json",
                response.toString(),
            )
        }

    private fun handleRecentlyReviewedCards(session: IHTTPSession): Response =
        runBlocking {
            val files = mutableMapOf<String, String>()
            session.parseBody(files)
            val body = files["postData"] ?: ""
            val json = JSONObject(body)
            val query = json.getString("query")
            val durationMinutes = json.optInt("durationMinutes", 60)
            val col = collectionGetter()
            val currentTimeMillis = currentTimeMillis()
            val currentTimeSeconds = currentTimeMillis / 1000
            val cutoffTimeSeconds = currentTimeSeconds - (durationMinutes * 60)

            if (BuildConfig.DEBUG) {
                Log.d(TAG, "=== DEBUG: recentlyReviewedCards ===")
                Log.d(TAG, "Query: $query, Duration: $durationMinutes minutes")
                Log.d(TAG, "Current time (seconds): $currentTimeSeconds (${Date(currentTimeMillis)})")
                Log.d(TAG, "Cutoff time (seconds): $cutoffTimeSeconds (${Date(cutoffTimeSeconds * 1000)})")
                Log.d(TAG, "Looking for reviews >= $cutoffTimeSeconds")
            }

            val matchingCardIds = col.findCards(query)
            if (BuildConfig.DEBUG) {
                Log.d(TAG, "Found ${matchingCardIds.size} cards matching query")
            }

            if (matchingCardIds.isEmpty()) {
                service?.updateNotificationWithApiCall(
                    "/recentlyReviewedCards",
                    "0 cards (no matches)",
                )
                val response =
                    JSONObject().apply {
                        put("result", JSONArray())
                        put("timestamp", currentTimeMillis)
                        put("durationMinutes", durationMinutes)
                        put("cutoffTimestamp", cutoffTimeSeconds * 1000)
                        put("oldestReviewTimestamp", JSONObject.NULL)
                        put("oldestReviewTime", JSONObject.NULL)
                        put("error", JSONObject.NULL)
                    }
                return@runBlocking newFixedLengthResponse(
                    Response.Status.OK,
                    "application/json",
                    response.toString(),
                )
            }

            // Changed: Store card IDs multiple times (once per review)
            val recentlyReviewedCards = mutableListOf<Long>()
            var oldestReviewTimestamp: Long? = null

            val cardsToDebug = matchingCardIds.take(3)
            for ((index, cardId) in matchingCardIds.withIndex()) {
                try {
                    val reviewLogs = col.getReviewLogs(cardId)
                    val recentGoodOrEasyReviews =
                        reviewLogs.filter { log ->
                            log.time >= cutoffTimeSeconds && (log.buttonChosen == 3 || log.buttonChosen == 4)
                        }

                    if (BuildConfig.DEBUG && cardId in cardsToDebug) {
                        Log.d(TAG, "--- Card $cardId (${index + 1}/${matchingCardIds.size}) ---")
                        Log.d(TAG, "Review logs count: ${reviewLogs.size}")
                        reviewLogs.take(3).forEachIndexed { i, log ->
                            val reviewTime = Date(log.time * 1000)
                        }
                        if (reviewLogs.isNotEmpty()) {
                            val newest = reviewLogs.maxByOrNull { it.time }?.time
                            val oldest = reviewLogs.minByOrNull { it.time }?.time
                            Log.d(TAG, "  Oldest review: $oldest (${Date(oldest!! * 1000)})")
                            Log.d(TAG, "  Newest review: $newest (${Date(newest!! * 1000)})")
                            Log.d(TAG, "  Cutoff: $cutoffTimeSeconds (${Date(cutoffTimeSeconds * 1000)})")
                            Log.d(TAG, "  Is newest >= cutoff? ${newest >= cutoffTimeSeconds}")
                        }
                        val allRecentReviews = reviewLogs.filter { it.time >= cutoffTimeSeconds }
                        Log.d(TAG, "  Total reviews in time window: ${allRecentReviews.size}")
                        Log.d(TAG, "  Good/Easy reviews in time window: ${recentGoodOrEasyReviews.size}")
                        if (allRecentReviews.isNotEmpty()) {
                            val buttons = allRecentReviews.map { "btn=${it.buttonChosen}" }.joinToString(", ")
                            Log.d(TAG, "  Buttons in time window: $buttons")
                        }
                    }

                    // Changed: Add cardId once for EACH Good/Easy review, not just once per card
                    for (review in recentGoodOrEasyReviews) {
                        recentlyReviewedCards.add(cardId)

                        if (oldestReviewTimestamp == null || review.time < oldestReviewTimestamp) {
                            oldestReviewTimestamp = review.time
                        }
                    }
                } catch (e: Exception) {
                    if (BuildConfig.DEBUG) {
                        Log.w(TAG, "Error getting review logs for card $cardId", e)
                    }
                }
            }

            if (BuildConfig.DEBUG) {
                Log.d(TAG, "Final count: ${recentlyReviewedCards.size} reviews with Good/Easy")
                Log.d(TAG, "=== END DEBUG ===")
            }

            val oldestReviewTimeFormatted =
                oldestReviewTimestamp?.let { timestamp ->
                    val date = Date(timestamp * 1000)
                    SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(date)
                }

            service?.updateNotificationWithApiCall(
                "/recentlyReviewedCards",
                if (oldestReviewTimeFormatted != null) {
                    "${recentlyReviewedCards.size}/3300 cards (oldest: $oldestReviewTimeFormatted)"
                } else {
                    "${recentlyReviewedCards.size}/3300 cards in ${durationMinutes}m"
                },
            )

            val response =
                JSONObject().apply {
                    put("result", JSONArray(recentlyReviewedCards))
                    put("timestamp", currentTimeMillis)
                    put("durationMinutes", durationMinutes)
                    put("cutoffTimestamp", cutoffTimeSeconds * 1000)
                    put("oldestReviewTimestamp", oldestReviewTimestamp?.let { it * 1000 } ?: JSONObject.NULL)
                    put("oldestReviewTime", oldestReviewTimeFormatted ?: JSONObject.NULL)
                    put("error", JSONObject.NULL)
                }
            newFixedLengthResponse(
                Response.Status.OK,
                "application/json",
                response.toString(),
            )
        }

    private fun handleHealth(): Response {
        val response =
            JSONObject().apply {
                put("status", "ok")
                put("timestamp", currentTimeMillis())
                put("error", JSONObject.NULL)
            }
        return newFixedLengthResponse(
            Response.Status.OK,
            "application/json",
            response.toString(),
        )
    }

    /**
     * Returns current time in milliseconds.
     * This is used for API response timestamps and is not part of Anki's scheduling logic.
     */
    @Suppress("DirectSystemCurrentTimeMillisUsage")
    private fun currentTimeMillis(): Long = System.currentTimeMillis()
}
