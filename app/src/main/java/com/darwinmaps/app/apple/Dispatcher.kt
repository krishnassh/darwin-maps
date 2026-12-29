package com.darwinmaps.app.apple

import com.darwinmaps.app.LatLon
import com.darwinmaps.app.MapsException
import com.darwinmaps.app.objects
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.Locale
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/** What the iPhone's location services call themselves. */
const val IOS_USER_AGENT = "geod/1 CFNetwork/3826.400.120 Darwin/25.1.0"

private const val IOS_BUILD = "26.1.23B85"

/**
 * Sends a request to one of the servers of the iPhone's Maps app and gives back the body of the
 * answer. Both ways the message is wrapped in Apple's ARPC, which numbers the kind of request.
 */
suspend fun OkHttpClient.arpc(url: String, locale: String, kind: Int, what: String, body: ByteArray): ByteArray {
    val wrapped = ByteArrayOutputStream()
    DataOutputStream(wrapped).apply {
        writeShort(1)
        writeUTF(locale)
        writeUTF("com.apple.Maps")
        writeUTF(IOS_BUILD)
        writeInt(kind)
        writeInt(body.size)
        write(body)
    }
    val answer = send(Request.Builder().url(url).header("User-Agent", IOS_USER_AGENT)
        .post(wrapped.toByteArray().toRequestBody()).build())
    if (answer.status != 200) throw StatusException(what, answer.status)
    // A version of two bytes, the kind and the length of four each, then the message.
    val bytes = answer.bytes
    if (bytes.size < 10) throw MapsException("Apple Maps has no $what to give right now")
    val length = (6..9).fold(0L) { all, i -> all shl 8 or (bytes[i].toLong() and 0xff) }
    if (length != bytes.size - 10L) throw MapsException("Apple Maps has no $what to give right now")
    return bytes.copyOfRange(10, bytes.size)
}

/** An entry under a search box. */
private const val AUTOCOMPLETE = 10
private const val SEARCH = 1
private const val AT_POINT = 4
private const val LOOKUP = 5

/** The parts of a place that can be asked for, by Apple's numbers. */
private val LISTED = listOf(1, 2, 4, 5)
private val CARD = listOf(1, 2, 4, 5, 6, 15, 16, 22, 23, 54, 64, 65, 66, 83, 84, 86, 89, 94, 96)

/** How many of a part to send, where one is not enough. */
private val MANY = mapOf(6 to 10, 65 to 10, 84 to 20, 94 to 20)

/** What the companies that Apple has its facts from are called. */
private val VENDORS = mapOf(
    "com.apple" to "Apple", "com.yelp" to "Yelp", "com.foursquare" to "Foursquare",
    "com.foursquare_v2" to "Foursquare", "com.opentable" to "OpenTable", "com.tripadvisor" to "Tripadvisor",
    "com.booking" to "Booking.com", "org.wikipedia" to "Wikipedia", "siri_kg" to "Wikipedia",
)

/** The kinds of address, by Apple's numbers. */
private val PLACE_TYPES = mapOf(
    1L to "COUNTRY", 2L to "ADMINISTRATIVE_AREA", 4L to "SUB_ADMINISTRATIVE_AREA", 16L to "LOCALITY",
    48L to "ISLAND",
)

private val UNITS = mapOf(2L to "METERS", 5L to "KILOMETERS", 6L to "SQUARE_KILOMETERS")
private const val PRICE_RANGE = 3L
private const val SPECIAL_HOURS = 2L

/** Named as the pages of maps.apple.com name them, which is what the app reads. */
private val PLACES = ProtoSchema("""
    Place 1=muid:u 4=component*:Component
    Component 1=type:i 7=attribution:Attribution 8=value*:Value
    Attribution 1=vendorId:s 4=attributionUrls*:s
    Value 1=entity:Entity 2=placeInfo:PlaceInfo 4=bounds:Bounds 5=address:Addresses 6=rating:Rating 15=amenities:Amenities 16=styleAttributes:Style 22=textBlock:TextBlock 23=factoid:Factoid 64=businessHours:Hours 65=placeCollection:Collection 83=containmentPlace:Containment 84=categorizedPhotos:Photos 86=about:About 89=templatePlace:Template 94=actionData:Action 96=poiClaim:Claim
    Entity 2=telephone:s 6=url:s 10=name*:Text 25=styleAttributes:Style
    Text 3=stringValue:s
    Style 1=attribute*:Attribute
    Attribute 1=key:i 2=value:i
    PlaceInfo 1=center:LatLng 4=timezone:Timezone
    LatLng 1=lat:d 2=lng:d
    Timezone 1=identifier:s
    Bounds 1=mapRegion:Region 2=displayMapRegion:Region
    Region 5=southLat:d 6=westLng:d 7=northLat:d 8=eastLng:d
    Addresses 1=localizedAddress*:Localized
    Localized 3=address:Address
    Address 11=formattedAddressLines*:s
    Rating 1=ratingType:i 2=score:d 3=maxScore:d 4=numRatingsUsedForScore:i 5=appleRatingCategory*:Text
    Amenities 2=amenityV2*:Amenity
    Amenity 2=amenityPresent:t 5=name*:Text
    TextBlock 1=title:s 2=text:s 3=attributionUrl:s
    Factoid 1=title:s 3=number:d 6=unit:i
    Hours 1=weeklyHours*:Day 2=start:i 3=end:i 6=hoursType:i
    Day 1=day*:i 2=timeRange*:Range
    Range 1=from:i 2=to:i
    Containment 2=containmentLine:Format
    Format 3=formatString*:s
    Photos 2=categoryName*:Text 3=photo*:Captioned
    Captioned 5=photo:Photo 12=attribution:Attribution
    Photo 2=photoVersion*:Version
    Version 3=url:s 4=urlType:i
    Collection 1=displayTitle*:Text 3=photo*:Captioned 4=collectionId:Id
    Id 1=shardedId:Sharded
    Sharded 1=muid:u 3=resultProviderId:i
    About 1=text*:Text
    Template 1=templateData*:TemplateData 1000=module:s
    TemplateData 1=mapsId:Id 3=title*:Text 5=poiIcon:Style 7=footer:Footer
    Footer 2=ratingData:RatingData 3=categoryData:Category
    RatingData 1=rating*:Rating
    Category 1=categoryName*:Text
    Action 1=actionTitle*:Text 3=actionLink*:ActionLink
    ActionLink 2=link*:Link
    Link 2=quickLinkParams:Target 3=appClipParams:Target
    Target 2=url:s
    Claim 2=isClaimable:t 3=claimUrl:s
""")

private val SUGGESTIONS = ProtoSchema("""
    Entry 1=highlightMain:Line 2=highlightExtra:Line 5=business:Spot 6=address:Area
    Line 1=line:s
    Spot 1=center:LatLng 2=muid:u
    Area 1=center:LatLng 2=opaqueGeoId:u 4=placeType:i
    LatLng 1=lat:d 2=lng:d
""")

/** The server that the iPhone's Maps app searches with. */
class Dispatcher(
    private val http: OkHttpClient,
    private val language: String,
    private val region: String,
    private val url: String = "https://gsp-ssl.ls.apple.com/dispatcher.arpc",
) {
    private suspend fun ask(type: Int, parts: List<Int>, what: String, question: Pb.() -> Unit): List<PbField> {
        val country = region.ifEmpty { "US" }
        val body = Pb().apply {
            message(2) {
                string(1, country)
                string(3, language)
                int(19, 1) // Without it airports are not found.
            }
            string(3, language)
            for (part in parts) message(5) {
                int(1, part)
                int(3, MANY[part] ?: 1)
                // A part is only sent if it has a filter, which is numbered after it.
                message(5) {
                    message(part) {
                        when (part) {
                            15, 23, 54 -> int(1, 1)
                            66 -> int(2, 1)
                        }
                    }
                }
            }
            int(7, type)
            message(8, question)
            string(9, country)
        }.done()
        val answer = readProto(http.arpc(url, "${language}_$country", 60, what, body))
        val status = answer.firstOrNull { it.number == 1 }?.value ?: 0
        if (status != 0L) throw MapsException("Apple Maps has no $what to give right now")
        return answer
    }

    /** Suggestions for what is being typed, as the entries of the web page's search box. */
    suspend fun suggest(query: String, near: LatLon?): JSONArray {
        val answer = ask(AUTOCOMPLETE, LISTED, "search") {
            message(10) {
                int(1, 1)
                message(3) {
                    string(1, query)
                    message(2) { around(near) }
                    int(3, 6)
                }
            }
        }
        return entries(answer)
    }

    /** The places a search finds, in full enough to list them. */
    suspend fun search(query: String, near: LatLon?, limit: Int): List<JSONObject> = places(ask(SEARCH, LISTED, "search") {
        message(1) {
            int(2, limit)
            string(3, query)
            message(4) { around(near) }
        }
    })

    /** One place by its ID, with everything about it, or with only its whereabouts. */
    suspend fun lookup(id: String, listed: Boolean = false): JSONObject? {
        val muid = id.toULongOrNull() ?: return null
        return places(ask(LOOKUP, if (listed) LISTED else CARD, "place page") {
            message(5) { int(2, muid.toLong()) }
        }).firstOrNull()
    }

    /** What is at a point. */
    suspend fun at(point: LatLon): JSONObject? = places(ask(AT_POINT, LISTED, "address page") {
        message(4) {
            message(1) {
                double(1, point.lat)
                double(2, point.lon)
            }
        }
    }).firstOrNull()

    /** The area to favour: a few kilometres around a point, or else the world. */
    private fun Pb.around(point: LatLon?) = message(1) {
        val south = point?.let { it.lat - 0.05 } ?: -85.0
        val north = point?.let { it.lat + 0.05 } ?: 85.0
        val west = point?.let { it.lon - 0.05 } ?: -180.0
        val east = point?.let { it.lon + 0.05 } ?: 180.0
        double(5, south)
        double(6, west)
        double(7, north)
        double(8, east)
    }

    companion object {
        private fun List<PbField>.all(number: Int) = filter { it.number == number && it.wire == 2 }

        /** The places in an answer. */
        fun places(answer: List<PbField>): List<JSONObject> =
            answer.all(4).map { shaped(PLACES.read("Place", it.fields())) }

        fun entries(answer: List<PbField>): JSONArray {
            val entries = JSONArray()
            val found = answer.all(3).flatMap { it.fields().all(10) }.flatMap { it.fields().all(1) }
                .flatMap { it.fields().all(3) }
            for (field in found) {
                val entry = SUGGESTIONS.read("Entry", field.fields())
                entry.optJSONObject("address")?.let { it.put("placeType", PLACE_TYPES[it.optLong("placeType")].orEmpty()) }
                entries.put(entry)
            }
            return entries
        }

        /** Words in the way of the web pages what the phone's answer has in numbers. */
        private fun shaped(place: JSONObject): JSONObject {
            for (component in place.optJSONArray("component").objects()) {
                component.optJSONObject("attribution")?.name()
                val values = component.optJSONArray("value").objects()
                for (value in values) shape(value, component.optJSONObject("attribution"))
                // The overall rating comes anywhere among those for each thing rated, and is read first.
                if (values.any { it.has("rating") }) component.put("value", JSONArray(values.sortedBy {
                    it.optJSONObject("rating")?.has("appleRatingCategory") == true
                }))
            }
            return place
        }

        private fun JSONObject.name() = VENDORS[optString("vendorId")]?.let { put("displayName", it) }

        private fun shape(value: JSONObject, attribution: JSONObject?) {
            value.optJSONObject("address")?.optJSONArray("localizedAddress")?.optJSONObject(0)
                ?.optJSONObject("address")?.let { address ->
                    val lines = address.optJSONArray("formattedAddressLines")
                    val all = List(lines?.length() ?: 0) { lines!!.optString(it) }
                    // In short it is all of it but the country.
                    address.put("shortAddress", (if (all.size > 1) all.dropLast(1) else all).joinToString(", "))
                    value.put("addressObject", address)
                }
            value.optJSONObject("rating")?.let { rating(it) }
            value.optJSONObject("factoid")?.let {
                it.put("unit", "UNIT_TYPE_" + (UNITS[it.optLong("unit")] ?: "COUNT"))
            }
            value.optJSONObject("textBlock")?.let { block ->
                val url = attribution?.optJSONArray("attributionUrls")?.optString(0).orEmpty()
                if (block.optString("attributionUrl").isEmpty()) block.put("attributionUrl", url)
            }
            value.optJSONObject("businessHours")?.let { value.put("businessHours", hours(it)) }
            value.optJSONObject("categorizedPhotos")?.optJSONArray("photo").objects()
                .forEach { it.optJSONObject("attribution")?.name() }
            value.optJSONObject("templatePlace")?.let { template ->
                template.optJSONArray("templateData").objects().forEach { data ->
                    data.optJSONObject("footer")?.optJSONObject("ratingData")?.optJSONArray("rating").objects()
                        .forEach(::rating)
                }
                if (template.optString("module").endsWith("_AT_POI")) {
                    value.put("relatedPlace", JSONObject().put("type", "RELATED_PLACE_AT_POI"))
                }
            }
        }

        private fun rating(rating: JSONObject) {
            rating.put("ratingType", if (rating.optLong("ratingType") == PRICE_RANGE) "PRICE_RANGE" else "")
        }

        /** Apple numbers the days from Sunday as 1, and 0 is every day. */
        private fun hours(hours: JSONObject): JSONObject {
            val calendar = JSONArray()
            for (entry in hours.optJSONArray("weeklyHours").objects()) {
                val days = entry.optJSONArray("day")
                val index = JSONArray()
                for (i in 0 until (days?.length() ?: 0)) {
                    val day = days!!.optInt(i)
                    if (day == 0) for (each in 0..6) index.put(each) else index.put(day - 1)
                }
                calendar.put(JSONObject().put("daysIndex", index).put("timeRanges", entry.optJSONArray("timeRange") ?: JSONArray()))
            }
            val shaped = JSONObject().put("calendar", calendar)
            if (hours.optLong("hoursType") == SPECIAL_HOURS) {
                shaped.put("hoursType", "SPECIAL")
                    .put("start", "%d".format(Locale.US, hours.optLong("start")))
                    .put("end", "%d".format(Locale.US, hours.optLong("end")))
            }
            return shaped
        }
    }
}
