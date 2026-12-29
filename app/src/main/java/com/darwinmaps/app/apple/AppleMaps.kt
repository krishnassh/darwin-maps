// Ported from Go: server/ in krishnassh/darwin-maps (GPL-3.0).

package com.darwinmaps.app.apple

import com.darwinmaps.app.Fact
import com.darwinmaps.app.Guide
import com.darwinmaps.app.Hours
import com.darwinmaps.app.LatLon
import com.darwinmaps.app.Link
import com.darwinmaps.app.MapsException
import com.darwinmaps.app.Nearby
import com.darwinmaps.app.Place
import com.darwinmaps.app.PlaceDetails
import com.darwinmaps.app.PlacePhoto
import com.darwinmaps.app.Rating
import com.darwinmaps.app.Route
import com.darwinmaps.app.RoutePoint
import com.darwinmaps.app.Span
import com.darwinmaps.app.Step
import com.darwinmaps.app.Week
import com.darwinmaps.app.distanceOnEarth
import com.darwinmaps.app.map.Area
import com.darwinmaps.app.map.Box
import com.darwinmaps.app.objects
import java.io.IOException
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

private const val BASE = "https://maps.apple.com"
private const val USER_AGENT = "DarwinMaps/1.0 (Android)"

/** What the category buttons search for. */
private val CATEGORIES = mapOf("gas" to "gas stations", "groceries" to "grocery stores")

/**
 * The servers that the iPhone's Maps app asks, which need no developer key. They are private to
 * Apple, and can change or stop without notice. What they answer is put into the shape that the
 * pages of maps.apple.com had, which is what is read here.
 */
class AppleMaps(
    http: OkHttpClient,
    private val language: String,
    private val region: String,
    private val backup: OpenRoutes = OpenRoutes(http, language),
    private val dispatcher: Dispatcher = Dispatcher(http, language, region),
    private val directions: Directions = Directions(http, language, region),
) {
    private var routesClosedUntil = 0L

    suspend fun search(query: String, near: LatLon?, limit: Int = 20): List<Place> = coroutineScope {
        // Suggestions say where little more than that, and the search gives the rest.
        val full = async { dispatcher.search(query, near, limit) }
        val entries = dispatcher.suggest(query, near)
        places(answer(entries, full.await()), limit)
    }

    /** Cities, states and countries by that name. */
    suspend fun areas(query: String): List<Area> = coroutineScope {
        val entries = dispatcher.suggest(query, null)
        val found = entries.objects().mapNotNull { it.optJSONObject("address") }
            .filter { it.optString("placeType") in AREAS }.map { it.optString("opaqueGeoId") }.distinct().take(8)
        // Where each one ends is only said when it is asked for by name.
        val full = found.map { async { dispatcher.lookup(it, listed = true) } }.awaitAll().filterNotNull()
        areas(answer(entries, full))
    }

    suspend fun category(name: String, near: LatLon) =
        places(answer(JSONArray(), dispatcher.search(CATEGORIES[name] ?: name, near, 20)), 20)

    /** More about a place, or null if Apple knows nothing of it. */
    suspend fun place(id: String, imperial: Boolean): PlaceDetails? =
        dispatcher.lookup(id)?.let { details(it, id, imperial) }

    /** What is at a point, or null if Apple can't say. */
    suspend fun address(at: LatLon): PlaceDetails? = dispatcher.at(at)?.let { addressOf(it, at) }

    /** Asks Apple, and OpenStreetMap when Apple isn't giving out directions. */
    suspend fun routes(from: LatLon, to: LatLon, mode: String, avoidTolls: Boolean, avoidHighways: Boolean): List<Route> {
        if (System.currentTimeMillis() >= routesClosedUntil) {
            // It answers at once, or not at all.
            val answer = try {
                withTimeoutOrNull(6_000) {
                    directions.ask(from, to, mode, avoidTolls, avoidHighways)
                }
            } catch (e: IOException) {
                null
            }
            if (answer != null) return routes(answer, mode)
            // Not asked again for a while, as each try holds up the user.
            routesClosedUntil = System.currentTimeMillis() + 10 * 60_000
        }
        return try {
            backup.routes(from, to, mode, avoidTolls, avoidHighways)
        } catch (e: IOException) {
            // Perhaps it was only the phone that was offline.
            routesClosedUntil = 0
            throw e
        }
    }

    /** Seconds to get there by Apple's quickest route, or null if it doesn't say. Never asks the backup. */
    suspend fun time(from: LatLon, to: LatLon, mode: String, avoidTolls: Boolean, avoidHighways: Boolean): Int? {
        if (System.currentTimeMillis() < routesClosedUntil) return null
        return try {
            withTimeoutOrNull(5_000) {
                routes(directions.ask(from, to, mode, avoidTolls, avoidHighways), mode)
            }?.minOfOrNull { it.seconds }
        } catch (e: IOException) {
            null
        }
    }

    companion object {
        val JSON = "application/json".toMediaType()

        private fun JSONObject.at(vararg path: String): JSONObject? {
            var here: JSONObject? = this
            for (key in path) here = here?.optJSONObject(key)
            return here
        }

        /** The text under [key], which is left out, null or empty if there is none. */
        private fun JSONObject?.text(key: String) = if (this == null || isNull(key)) "" else optString(key)

        /** The first of a list of names. */
        private fun JSONObject?.name(key: String) =
            this?.optJSONArray(key)?.optJSONObject(0).text("stringValue")

        private fun JSONObject.point(): LatLon? {
            val at = LatLon(optDouble("lat"), optDouble("lng"))
            return if (at.lat.isNaN() || at.lon.isNaN()) null else at
        }

        private fun answer(entries: JSONArray, places: List<JSONObject>) = JSONObject()
            .put("globalResult", JSONObject().put("autocompleteResult",
                JSONObject().put("sections", JSONArray().put(JSONObject().put("entries", entries)))))
            .put("mapsResult", JSONArray(places.map { JSONObject().put("place", it) }))

        /** What was found: the suggestions in their order, then any other places. */
        fun places(answer: JSONObject, limit: Int): List<Place> {
            val full = answer.optJSONArray("mapsResult").objects().mapNotNull(::fullPlace)
            val byId = full.associateBy { it.id }
            val found = LinkedHashMap<String, Place>()
            fun add(place: Place) {
                if (place.name.isNotBlank() && found.size < limit) found.putIfAbsent(place.id, place)
            }
            val sections = answer.at("globalResult", "autocompleteResult")?.optJSONArray("sections")
            for (entry in sections.objects().flatMap { it.optJSONArray("entries").objects() }) {
                // Entries that are only words to search for have neither.
                val shown = entry.at("business") ?: entry.at("address") ?: continue
                val at = shown.at("center")?.point() ?: continue
                val id = shown.text("muid").ifEmpty { shown.text("opaqueGeoId") }.ifEmpty { "$at" }
                add(Place(id, entry.at("highlightMain").text("line"),
                    entry.at("highlightExtra").text("line").ifEmpty { byId[id]?.address.orEmpty() }, at,
                    byId[id]?.icon.orEmpty()))
            }
            // An address has no ID where it is searched for, but has one where it is suggested.
            for (place in full) {
                val suggested = found.values.any { it.name == place.name && distanceOnEarth(
                    it.location.lat, it.location.lon, place.location.lat, place.location.lon) < 300 }
                if (PlaceDetails.hasPage(place.id) || !suggested) add(place)
            }
            return found.values.toList()
        }

        private val AREAS = setOf("COUNTRY", "ADMINISTRATIVE_AREA", "SUB_ADMINISTRATIVE_AREA", "LOCALITY", "ISLAND")

        /** The areas among what was found, as far as Apple says where they end. */
        fun areas(answer: JSONObject): List<Area> {
            val boxes = answer.optJSONArray("mapsResult").objects().mapNotNull { it.at("place") }.associate { place ->
                place.text("muid") to boxOf(place.optJSONArray("component").objects().flatMap { it.optJSONArray("value").objects() })
            }
            val sections = answer.at("globalResult", "autocompleteResult")?.optJSONArray("sections")
            return sections.objects().flatMap { it.optJSONArray("entries").objects() }.mapNotNull { entry ->
                val shown = entry.at("address")?.takeIf { it.text("placeType") in AREAS } ?: return@mapNotNull null
                val id = shown.text("opaqueGeoId")
                val box = boxes[id]?.takeIf { it.north > it.south && it.width > 0 } ?: return@mapNotNull null
                Area(id, entry.at("highlightMain").text("line"), entry.at("highlightExtra").text("line"), box)
            }.distinctBy { it.id }.take(8)
        }

        private fun boxOf(facts: List<JSONObject>): Box? {
            // The other region that Apple gives, mapRegion, is a mere point for some states, and
            // reaches to the farthest islands of some countries.
            val shown = facts.firstNotNullOfOrNull { it.at("bounds", "displayMapRegion") ?: it.at("bounds", "mapRegion") } ?: return null
            val box = Box(shown.optDouble("southLat"), shown.optDouble("westLng"), shown.optDouble("northLat"), shown.optDouble("eastLng"))
            if (box.width < 300) return box
            // New Zealand has land on both sides of the date line, which comes out as all around the world.
            val center = facts.firstNotNullOfOrNull { it.at("placeInfo", "center") } ?: return null
            val squareKm = facts.mapNotNull { it.at("factoid") }.firstOrNull { it.text("unit") == "UNIT_TYPE_SQUARE_KILOMETERS" }
                ?.optDouble("number") ?: return null
            val lat = center.optDouble("lat")
            val lon = center.optDouble("lng")
            val up = 1.45 * sqrt(squareKm) / 111.2
            val aside = up / cos(Math.toRadians(lat)).coerceAtLeast(0.1)
            fun around(x: Double) = (x + 540) % 360 - 180
            return if (aside > 90) null else Box(lat - up, around(lon - aside), lat + up, around(lon + aside))
        }

        private fun fullPlace(result: JSONObject): Place? {
            var name = ""
            var address = ""
            var street = ""
            var icon = ""
            var center: LatLon? = null
            val place = result.at("place") ?: return null
            for (component in place.optJSONArray("component").objects()) {
                val value = component.optJSONArray("value")?.optJSONObject(0) ?: continue
                value.at("entity")?.let { name = it.name("name") }
                (value.at("styleAttributes") ?: value.at("entity", "styleAttributes"))?.let { icon = iconName(it) }
                value.at("addressObject")?.let {
                    address = it.text("shortAddress")
                    street = it.optJSONArray("formattedAddressLines")?.optString(0).orEmpty()
                }
                value.at("placeInfo", "center")?.let { center = it.point() }
            }
            val at = center ?: return null
            // An address is called by its first line.
            return Place(place.text("muid").ifEmpty { "$at" }, name.ifEmpty { street }.ifEmpty { address }, address, at, icon)
        }

        /** What tiles and the icon service call a place's looks, as "4:226,6:8". */
        private fun iconName(style: JSONObject): String {
            val all = style.optJSONArray("attribute").objects().associate { it.optInt("key") to it.optInt("value") }
            // Without a colour and a rank the service draws a grey dot, and small places often lack them.
            val color = all[COLOR] ?: COLORS.entries.firstOrNull { all[KIND] in it.value }?.key ?: return ""
            return (all + mapOf(COLOR to color, RANK to (all[RANK] ?: 2))).entries
                .joinToString(",") { "${it.key}:${it.value}" }
        }

        /** The start of 2001, from which Apple counts its times, in seconds since 1970. */
        private const val APPLE_EPOCH = 978_307_200L

        private const val KIND = 6
        private const val COLOR = 82
        private const val RANK = 89
        private val RANKED = Regex("(?<![0-9])$RANK:[0-9]+")
        /** The colour that Apple gives to each kind of place, as seen on places that have both. */
        private val COLORS = mapOf(
            1 to setOf(8, 14, 17, 20, 22, 101, 102, 103, 112, 120, 159, 171, 226, 285, 289, 314, 320, 335, 368, 374),
            3 to setOf(11, 145, 165, 237, 377, 415),
            7 to setOf(13, 18, 125),
            8 to setOf(19, 122, 123, 299),
            9 to setOf(6, 10, 141),
            10 to setOf(24, 188, 216, 217),
            11 to setOf(131, 263),
        )

        // The containment line marks the part to link, as "{s:s}Florida, US{/s:s}".
        private val LINE_MARKS = Regex("\\{/?[a-z]:[a-z]\\}")

        /** The address of a place that was found at a point. */
        fun addressOf(place: JSONObject, at: LatLon): PlaceDetails? {
            val address = place.optJSONArray("component").objects().flatMap { it.optJSONArray("value").objects() }
                .firstNotNullOfOrNull { it.at("addressObject") } ?: return null
            val lines = address.optJSONArray("formattedAddressLines")
            return PlaceDetails("", category = address.text("shortAddress"),
                location = List(lines?.length() ?: 0) { lines!!.optString(it) },
                coordinates = PlaceDetails.coordinates(at.lat, at.lon))
        }

        /** Reads all there is about a place. */
        fun details(place: JSONObject, id: String, imperial: Boolean): PlaceDetails? {
            var named = false
            var zone = ""
            var usual: Week? = null
            var special: Week? = null
            var details = PlaceDetails(id)
            for (component in place.optJSONArray("component").objects()) {
                // Ratings from elsewhere say on the component who gathered them.
                val source = component.at("attribution").text("displayName")
                for (v in component.optJSONArray("value").objects()) {
                    v.at("entity")?.let {
                        named = it.name("name").isNotEmpty()
                        details = details.copy(phone = it.text("telephone"), website = it.text("url"))
                    }
                    v.at("addressObject")?.let {
                        val lines = it.optJSONArray("formattedAddressLines")
                        details = details.copy(location = it.text("locationAddress").ifEmpty { null }?.split('\n')
                            ?: List(lines?.length() ?: 0) { i -> lines!!.optString(i) })
                    }
                    v.at("placeInfo")?.let { info ->
                        zone = info.at("timezone").text("identifier")
                        info.at("center")?.point()?.let {
                            details = details.copy(coordinates = PlaceDetails.coordinates(it.lat, it.lon))
                        }
                    }
                    v.at("styleAttributes")?.let { details = details.copy(icon = iconName(it)) }
                    v.at("factoid")?.let {
                        val unit = it.text("unit").removePrefix("UNIT_TYPE_").lowercase(java.util.Locale.ROOT)
                        val number = it.optDouble("number")
                        if (!number.isNaN()) details = details.copy(facts = details.facts +
                            Fact(it.text("title"), PlaceDetails.factValue(number, unit, imperial)))
                    }
                    v.at("rating")?.let { details = rated(details, it, source) }
                    v.at("businessHours")?.let {
                        val week = week(it) ?: return@let
                        if (week.during == null) usual = week else special = week
                    }
                    v.at("containmentPlace", "containmentLine")?.optJSONArray("formatString")?.optString(0)?.let {
                        details = details.copy(category = it.replace(LINE_MARKS, ""))
                    }
                    v.at("textBlock")?.takeIf { it.text("title") == "Wikipedia" }?.let {
                        details = details.copy(about = it.text("text"), aboutUrl = it.text("attributionUrl"))
                    }
                    // What the business says of itself, unless Wikipedia has something.
                    v.at("about")?.let {
                        if (details.about.isEmpty()) details = details.copy(about = it.name("text"))
                    }
                    v.at("amenities")?.let {
                        details = details.copy(amenities = it.optJSONArray("amenityV2").objects()
                            .filter { one -> one.optBoolean("amenityPresent") }.map { one -> one.name("name") }
                            .filter { name -> name.isNotEmpty() }.distinct())
                    }
                    v.at("templatePlace")?.let {
                        details = details.copy(nearby = it.optJSONArray("templateData").objects().mapNotNull(::nearby))
                    }
                    v.at("relatedPlace")?.let { details = details.copy(sameAddress = it.text("type") == "RELATED_PLACE_AT_POI") }
                    v.at("actionData")?.let {
                        val title = it.name("actionTitle")
                        val url = it.optJSONArray("actionLink").objects()
                            .flatMap { action -> action.optJSONArray("link").objects() }
                            .map { link -> link.at("quickLinkParams").text("url").ifEmpty { link.at("appClipParams").text("url") } }
                            .firstOrNull { url -> url.startsWith("https://") }
                        if (title.isNotEmpty() && url != null && details.links.none { link -> link.title == title }) {
                            details = details.copy(links = details.links + Link(title, url))
                        }
                    }
                    v.at("poiClaim")?.takeIf { it.optBoolean("isClaimable") }?.let {
                        details = details.copy(claimUrl = it.text("claimUrl"))
                    }
                    v.at("categorizedPhotos")?.let {
                        val first = it.optJSONArray("photo")?.optJSONObject(0)
                        val url = first?.sized(600, 600).orEmpty()
                        if (url.isNotEmpty() && details.photos.size < 3) details = details.copy(photos = details.photos +
                            PlacePhoto(it.name("categoryName"), url, first?.at("attribution").text("displayName")))
                    }
                    v.at("placeCollection")?.let {
                        val at = it.at("collectionId", "shardedId")
                        val image = it.optJSONArray("photo")?.optJSONObject(0)?.sized(600, 400).orEmpty()
                        val title = it.name("displayTitle")
                        if (title.isNotEmpty() && image.isNotEmpty() && PlaceDetails.hasPage(at.text("muid")) &&
                            details.guides.size < 12) {
                            details = details.copy(guides = details.guides + Guide(title, it.at("publisher").text("name"), image,
                                "$BASE/guides?curated=${at.text("muid")}&_provider=${at.text("resultProviderId")}"))
                        }
                    }
                }
            }
            (usual ?: special)?.let {
                details = details.copy(hours = Hours(it, special, zone))
            }
            return if (named) details else null
        }

        /** Adds one of the page's ratings: a price range, a share who liked it, or marks. */
        private fun rated(details: PlaceDetails, rating: JSONObject, source: String): PlaceDetails {
            val score = rating.optDouble("score", 0.0)
            val most = rating.optDouble("maxScore", 0.0)
            val count = rating.optInt("numRatingsUsedForScore")
            if (rating.text("ratingType") == "PRICE_RANGE") {
                val sign = rating.text("currencySymbol").ifEmpty { "$" }
                return if (score < 1) details
                else details.copy(facts = details.facts + Fact("Price", sign.repeat(score.roundToInt())))
            }
            if (most <= 0 || count <= 0) return details
            val apple = most == 100.0
            val value = if (apple) "${score.roundToInt()}%"
            else "%.1f / %d".format(java.util.Locale.US, score, most.roundToInt())
            val name = rating.name("appleRatingCategory").ifEmpty { if (apple) "" else source }
            return details.copy(ratings = details.ratings + Rating(name, count, value))
        }

        /** A week of opening hours. Apple counts the ends of a special one from the start of 2001. */
        private fun week(hours: JSONObject): Week? {
            val days = MutableList(7) { emptyList<Span>() }
            var any = false
            for (entry in hours.optJSONArray("calendar").objects()) {
                val index = entry.optJSONArray("daysIndex") ?: continue
                val spans = entry.optJSONArray("timeRanges").objects().map {
                    val from = it.optInt("from")
                    val to = it.optInt("to")
                    Span(from, if (to <= from) to + Hours.DAY else to)
                }
                for (i in 0 until index.length()) {
                    val day = index.optInt(i, -1)
                    if (day in 0..6) {
                        days[day] = spans
                        any = true
                    }
                }
            }
            if (!any) return null
            if (hours.text("hoursType") != "SPECIAL") return Week(days)
            val from = hours.text("start").toLongOrNull() ?: return null
            val until = hours.text("end").toLongOrNull() ?: return null
            return Week(days, from + APPLE_EPOCH..until + APPLE_EPOCH)
        }

        private fun nearby(entry: JSONObject): Nearby? {
            val id = entry.at("mapsId", "shardedId").text("muid")
            val name = entry.name("title")
            if (name.isEmpty() || !PlaceDetails.hasPage(id)) return null
            val footer = entry.at("footer") ?: JSONObject()
            val rating = footer.at("ratingData")?.optJSONArray("rating").objects()
                .firstOrNull { it.text("ratingType") != "PRICE_RANGE" }
            val note = footer.at("categoryData").name("categoryName").ifEmpty {
                if (rating == null) "" else {
                    val count = rating.optInt("numRatingsUsedForScore")
                    val score = rating.optDouble("score")
                    // Apple's own count is of how many in a hundred liked it.
                    if (rating.optDouble("maxScore") == 100.0) "%d%% (%,d)".format(java.util.Locale.US, score.roundToInt(), count)
                    else "★ %.1f (%,d)".format(java.util.Locale.US, score, count)
                }
            }
            // At a lesser rank the icon service draws only a dot.
            val icon = entry.at("poiIcon")?.let(::iconName).orEmpty().replace(RANKED, "$RANK:2")
            return Nearby(id, name, icon, note)
        }

        /** The picture at about the size asked for, where Apple offers to make one. */
        private fun JSONObject.sized(width: Int, height: Int): String {
            val versions = at("photo")?.optJSONArray("photoVersion").objects()
            val template = versions.firstOrNull { it.text("urlType") == "URL_TYPE_AMP_TEMPLATE" }
                ?: return versions.firstOrNull().text("url")
            return template.text("url").replace("{w}", "$width").replace("{h}", "$height")
                .replace("{c}", "bb").replace("{f}", "jpg")
        }

        private val TRANSPORT = mapOf("driving" to "AUTOMOBILE", "walking" to "WALKING", "cycling" to "BICYCLE")

        fun routes(answer: JSONObject, mode: String): List<Route> = answer.optJSONArray("waypointRoute").objects()
            // Never pass off a road route as a walking or cycling one.
            .filter { it.text("transportType") == TRANSPORT[mode] }
            .mapNotNull { way ->
                val line = ArrayList<LatLon>()
                val steps = ArrayList<Triple<Int, String, String>>()
                fun note(of: JSONObject) =
                    command(of.at("routePlanningInfo", "routePlanningDescription", "routeDescription"))
                var note = note(way)
                for (leg in way.optJSONArray("routeLeg").objects()) {
                    note = note.ifEmpty { note(leg) }
                    val first = line.size
                    leg.optJSONArray("decodedPathLeg").objects().mapNotNullTo(line) { it.at("location")?.point() }
                    for (step in leg.optJSONArray("step").objects()) {
                        // The key depends on the way of travel, e.g. drivingWalkingListInstruction.
                        val set = step.at("instructionSet") ?: continue
                        val words = set.keys().asSequence().filter { it.endsWith("ListInstruction") }.sorted()
                            .map { command(set.at(it)?.optJSONArray("normalCommand")?.optJSONObject(0)) }
                            .firstOrNull { it.isNotEmpty() } ?: continue
                        val at = step.optInt("maneuverStartPointIndex", step.optInt("stepEndPointIndex"))
                        steps += Triple(first + at, arrow(step.text("maneuverType"), way.text("drivingSide")), words)
                    }
                }
                route(way.optJSONArray("name")?.optJSONObject(0).text("name"), way.optDouble("distanceMeters"),
                    way.at("traversalTimes")?.optInt("estimatedSeconds") ?: 0, note, line, steps)
            }

        /** Turns Apple's manoeuvre names into the app's arrow names. */
        fun arrow(kind: String, drivingSide: String): String {
            if (kind.startsWith("ARRIVE")) return "ARRIVE"
            if (kind == "U_TURN") return kind
            val side = when { "LEFT" in kind -> "LEFT"; "RIGHT" in kind -> "RIGHT"; else -> "" }
            if ("RAMP" in kind) return "RAMP_" + side.ifEmpty { if (drivingSide == "LEFT_SIDE") "LEFT" else "RIGHT" }
            if (side.isEmpty()) return "STRAIGHT"
            val how = listOf("KEEP", "SLIGHT", "SHARP").firstOrNull { kind.startsWith(it) }
            return if (how == null) "${side}_TURN" else "${how}_$side"
        }

        private val TOKEN = Regex("\\{\\w+\\}")
        private val SPACES = Regex("\\s+")

        /** Fills in Apple's "{token}" templates. */
        fun command(command: JSONObject?): String {
            val format = command?.optJSONArray("formatString")?.optString(0) ?: return ""
            val arguments = command.optJSONArray("formatArgument").objects().associateBy { it.text("token") }
            return format.replace(TOKEN) { token ->
                val argument = arguments[token.value]
                argument?.at("stringSubstituteData").text("stringValue").ifEmpty { argument.text("valInt1") }
            }.replace(SPACES, " ").trim()
        }
    }
}

/** Puts a route together, or gives null for a line too short to follow. */
fun route(
    name: String, meters: Double, seconds: Int, note: String, line: List<LatLon>,
    /** Which point of the line, the arrow, and the words. */
    steps: List<Triple<Int, String, String>>,
): Route? {
    if (line.size < 2) return null
    var offset = 0.0
    val points = line.mapIndexed { i, at ->
        if (i > 0) offset += distanceOnEarth(line[i - 1].lat, line[i - 1].lon, at.lat, at.lon)
        RoutePoint(at.lat, at.lon, offset)
    }
    return Route(name, if (meters.isNaN()) offset else meters, seconds, note, points,
        steps.map { (at, type, words) -> Step(points[at.coerceIn(points.indices)].offset, words, type) }
            .sortedBy { it.offset })
}

/**
 * Directions over OpenStreetMap's roads, from the public Valhalla server of FOSSGIS. It is
 * run by volunteers for light use, so it is only the backup.
 */
class OpenRoutes(private val http: OkHttpClient, private val language: String) {
    suspend fun routes(from: LatLon, to: LatLon, mode: String, avoidTolls: Boolean, avoidHighways: Boolean): List<Route> {
        val request = Request.Builder().url("https://valhalla1.openstreetmap.de/route")
            .header("User-Agent", USER_AGENT)
            .post(request(from, to, mode, avoidTolls, avoidHighways, language).toString().toRequestBody(AppleMaps.JSON))
        val answer = http.send(request.build())
        // It says 400 both to a journey that can't be made and to a bad request.
        if (answer.status == 400) return emptyList()
        if (answer.status == 429) throw MapsException("Directions are busy. Try again in a moment")
        if (answer.status != 200) throw StatusException("directions", answer.status)
        return parse(JSONObject(String(answer.bytes)))
    }

    companion object {
        fun request(from: LatLon, to: LatLon, mode: String, avoidTolls: Boolean, avoidHighways: Boolean, language: String): JSONObject {
            val costing = when (mode) { "walking" -> "pedestrian"; "cycling" -> "bicycle"; else -> "auto" }
            val request = JSONObject()
                .put("locations", JSONArray(listOf(from, to).map { JSONObject().put("lat", it.lat).put("lon", it.lon) }))
                .put("costing", costing).put("alternates", 2).put("units", "kilometers").put("language", language)
            if (costing == "auto" && (avoidTolls || avoidHighways)) {
                val options = JSONObject()
                if (avoidTolls) options.put("use_tolls", 0)
                if (avoidHighways) options.put("use_highways", 0)
                request.put("costing_options", JSONObject().put("auto", options))
            }
            return request
        }

        fun parse(answer: JSONObject): List<Route> {
            val trips = listOfNotNull(answer.optJSONObject("trip")) +
                answer.optJSONArray("alternates").objects().mapNotNull { it.optJSONObject("trip") }
            return trips.mapNotNull { trip ->
                val line = ArrayList<LatLon>()
                val steps = ArrayList<Triple<Int, String, String>>()
                val roads = HashMap<String, Double>()
                for (leg in trip.optJSONArray("legs").objects()) {
                    val first = line.size
                    line += polyline(leg.optString("shape"))
                    for (step in leg.optJSONArray("maneuvers").objects()) {
                        steps += Triple(first + step.optInt("begin_shape_index"), arrow(step.optInt("type")),
                            step.optString("instruction"))
                        val road = step.optJSONArray("street_names")?.optString(0).orEmpty()
                        if (road.isNotEmpty()) roads[road] = (roads[road] ?: 0.0) + step.optDouble("length", 0.0)
                    }
                }
                val summary = trip.optJSONObject("summary")
                // Called by the road it keeps to longest.
                route(roads.maxByOrNull { it.value }?.key.orEmpty(), (summary?.optDouble("length") ?: Double.NaN) * 1000,
                    summary?.optDouble("time", 0.0)?.roundToInt() ?: 0, "Route © OpenStreetMap contributors", line, steps)
            }
        }

        /** Google's encoding of a line, with six decimals. */
        fun polyline(text: String): List<LatLon> {
            val out = ArrayList<LatLon>()
            var at = 0
            fun next(): Int {
                var value = 0
                var shift = 0
                while (at < text.length) {
                    val c = text[at++].code - 63
                    value = value or (c and 0x1f shl shift)
                    shift += 5
                    if (c < 0x20) break
                }
                return if (value and 1 != 0) (value shr 1).inv() else value shr 1
            }
            var lat = 0
            var lon = 0
            while (at < text.length) {
                lat += next()
                lon += next()
                out += LatLon(lat / 1e6, lon / 1e6)
            }
            return out
        }

        /** Valhalla numbers its manoeuvres. */
        fun arrow(type: Int) = when (type) {
            4, 5, 6 -> "ARRIVE"
            9 -> "SLIGHT_RIGHT"; 10 -> "RIGHT_TURN"; 11 -> "SHARP_RIGHT"
            12, 13 -> "U_TURN"
            14 -> "SHARP_LEFT"; 15 -> "LEFT_TURN"; 16 -> "SLIGHT_LEFT"
            18, 20 -> "RAMP_RIGHT"; 19, 21 -> "RAMP_LEFT"
            23, 37 -> "KEEP_RIGHT"; 24, 38 -> "KEEP_LEFT"
            else -> "STRAIGHT"
        }
    }
}
