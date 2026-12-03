package com.conreo.couchytv.data

import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import okhttp3.Dispatcher
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.TimeUnit

private val entityId = Regex("Q[1-9][0-9]{0,12}")
private val languageCode = Regex("[a-z]{2,3}")
private val datedYear = Regex("^\\+([0-9]{4})-")
private val layoutMarks = Regex("[\u200E\u200F\u202A-\u202E\u2066-\u2069]")
private val hebrewPoints = Regex("[\u0591-\u05BD\u05BF\u05C1\u05C2\u05C4\u05C5\u05C7]")
private val titleSpacing = Regex("\\s+")

private val filmClasses = setOf("Q11424", "Q202866", "Q93204") // Film, animated film, documentary film.
private val seriesClasses = setOf("Q5398426", "Q1259759", "Q526877") // TV series, miniseries, web series.

internal fun wikidataSearchLanguage(title: String, localeLanguage: String): String =
    if (title.any { it in '\u05D0'..'\u05EA' }) "he"
    else localeLanguage.lowercase(Locale.ROOT).takeIf(languageCode::matches) ?: "en"

private fun normalizedTitle(value: String): String =
    Normalizer.normalize(value, Normalizer.Form.NFKC)
        .replace(layoutMarks, "").replace(hebrewPoints, "")
        .trim().replace(titleSpacing, " ").lowercase(Locale.ROOT)

/** Wikidata supplies identifiers only. Preview media still comes from Cinemeta or TMDB. */
internal object WikidataPreview {
    private val base = "https://www.wikidata.org/w/api.php".toHttpUrl()
    private val client = OkHttpClient.Builder()
        .dispatcher(Dispatcher().apply { maxRequestsPerHost = 2 })
        .followRedirects(false)
        .callTimeout(4, TimeUnit.SECONDS)
        .build()

    suspend fun findImdbId(title: String, year: Int, film: Boolean, language: String): String? =
        withTimeoutOrNull(5_000L) {
            val search = request(
                "action" to "wbsearchentities", "search" to title, "language" to language,
                "strictlanguage" to "1", "type" to "item", "limit" to "6",
            )
            val name = normalizedTitle(title)
            val ids = search?.items("search").orEmpty().filter { result ->
                val matched = (result["match"] as? JsonObject)?.string("text")
                listOfNotNull(matched, result.string("label")).any { normalizedTitle(it) == name }
            }.mapNotNull { it.string("id")?.takeIf(entityId::matches) }.distinct()
            if (ids.isEmpty()) return@withTimeoutOrNull null
            val response = request(
                "action" to "wbgetentities", "ids" to ids.joinToString("|"),
                "props" to "labels|aliases|claims", "languages" to language,
            )
            matchWikidataImdbId(response, ids, title, year, film, language)
        }

    private suspend fun request(vararg parameters: Pair<String, String>): JsonObject? {
        val url = base.newBuilder().addQueryParameter("format", "json")
        parameters.forEach { (key, value) -> url.addQueryParameter(key, value) }
        return readPreviewJson(client.newCall(Request.Builder().url(url.build())
            .header("Accept", "application/json")
            .header("User-Agent", "CouchyLauncher/1.0 (https://github.com/dikodahan/couchy-launcher)")
            .build()))
    }
}

internal fun matchWikidataImdbId(
    response: JsonObject?, ids: List<String>, title: String, year: Int, film: Boolean, language: String,
): String? {
    val entities = response?.get("entities") as? JsonObject ?: return null
    val name = normalizedTitle(title).takeIf(String::isNotEmpty) ?: return null
    val mediaClasses = if (film) filmClasses else seriesClasses
    val dateProperties = if (film) listOf("P577") else listOf("P580", "P577", "P571")
    return ids.mapNotNull { entities[it] as? JsonObject }.flatMap { entity ->
        val claims = entity["claims"] as? JsonObject ?: return@flatMap emptyList()
        if (claims.valuesFor("P31").none { (it as? JsonObject)?.string("id") in mediaClasses }) {
            return@flatMap emptyList()
        }
        val label = ((entity["labels"] as? JsonObject)?.get(language) as? JsonObject)?.string("value")
        val aliases = (entity["aliases"] as? JsonObject)?.items(language).orEmpty().mapNotNull { it.string("value") }
        val titles = claims.valuesFor("P1476").mapNotNull { (it as? JsonObject)?.string("text") }
        if ((listOfNotNull(label) + aliases + titles).none { normalizedTitle(it) == name }) {
            return@flatMap emptyList()
        }
        val dates = dateProperties.flatMap(claims::valuesFor)
        if (dates.none { date ->
                val time = date as? JsonObject ?: return@none false
                val precision = (time["precision"] as? JsonPrimitive)?.intOrNull ?: return@none false
                precision >= 9 && datedYear.find(time.string("time").orEmpty())
                    ?.groupValues?.get(1)?.toIntOrNull() == year
            }) return@flatMap emptyList()
        claims.valuesFor("P345").mapNotNull {
            (it as? JsonPrimitive)?.content?.takeIf(catalogId::matches)
        }
    }.distinct().singleOrNull()
}

private fun JsonObject.valuesFor(property: String): List<JsonElement> =
    items(property).filter { it.string("rank") != "deprecated" }.mapNotNull { claim ->
        val snak = claim["mainsnak"] as? JsonObject
        (snak?.get("datavalue") as? JsonObject)?.get("value")
    }
