package com.darwinmaps.app

import com.darwinmaps.app.apple.discIn
import com.darwinmaps.app.apple.flatIcon
import com.darwinmaps.app.apple.AppleMaps
import com.darwinmaps.app.apple.Directions
import com.darwinmaps.app.apple.Dispatcher
import com.darwinmaps.app.apple.Pb
import com.darwinmaps.app.apple.readProto
import com.darwinmaps.app.apple.MapKey
import com.darwinmaps.app.apple.OpenRoutes
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Most of these are the tests of the Go server this was ported from. */
class AppleMapsTest {
    @Test
    fun listsSuggestionsFirst() {
        val answer = JSONObject("""{
         "globalResult":{"autocompleteResult":{"sections":[{},{"entries":[
           {"highlightMain":{"line":"Palaces"},"query":{}},
           {"highlightMain":{"line":"Rajwada Palace"},"business":{"muid":"2","center":{"lat":3,"lng":4}}},
           {"highlightMain":{"line":"Rajwada Chowk"},"highlightExtra":{"line":"Indore"},"address":{"opaqueGeoId":"3","center":{"lat":5,"lng":6}}}]}]}},
         "mapsResult":[
          {"place":{"muid":"1","component":[{"value":[{"addressObject":{"shortAddress":"Barwani","formattedAddressLines":["Rajwada","Barwani"]}}]},
            {"value":[{"placeInfo":{"center":{"lat":1,"lng":2}}}]}]}},
          {"place":{"muid":"2","component":[{"value":[{"addressObject":{"shortAddress":"Sarafa Street"}}]},
            {"value":[{"placeInfo":{"center":{"lat":3,"lng":4}}}]}]}}]}""")
        val all = listOf(
            Place("2", "Rajwada Palace", "Sarafa Street", LatLon(3.0, 4.0)),
            Place("3", "Rajwada Chowk", "Indore", LatLon(5.0, 6.0)),
            Place("1", "Rajwada", "Barwani", LatLon(1.0, 2.0)))
        assertEquals(all, AppleMaps.places(answer, 10))
        assertEquals(all.take(1), AppleMaps.places(answer, 1))
        assertTrue(AppleMaps.places(JSONObject(), 5).isEmpty())
    }

    @Test
    fun listsASuggestedAddressOnce() {
        val answer = JSONObject("""{
         "globalResult":{"autocompleteResult":{"sections":[{"entries":[
           {"highlightMain":{"line":"1 King St"},"address":{"opaqueGeoId":"3","center":{"lat":5,"lng":6}}}]}]}},
         "mapsResult":[{"place":{"component":[{"value":[{"addressObject":{"shortAddress":"Pune","formattedAddressLines":["1 King St"]}}]},
           {"value":[{"placeInfo":{"center":{"lat":5.0001,"lng":6}}}]}]}}]}""")
        assertEquals(listOf("3"), AppleMaps.places(answer, 10).map { it.id })
    }

    @Test
    fun readsPlacesInFull() {
        val answer = JSONObject("""{"mapsResult":[
         {"place":{"muid":"1","component":[{"value":[{"entity":{"name":[{"stringValue":"No position"}]}}]}]}},
         {"place":{"component":[{"value":[{"addressObject":{"shortAddress":"1 Market St"}}]},
           {"value":[{"placeInfo":{"center":{"lat":1.5,"lng":-2}}}]},{"value":[]}]}},
         {"place":{"muid":"3","component":[{"value":[{"entity":{"name":[{"stringValue":"Cafe"}]}}]},
           {"value":[{"placeInfo":{"center":{"lat":3,"lng":4}}}]}]}}]}""")
        assertEquals(listOf(
            // An address has no name or ID of its own.
            Place("1.5,-2.0", "1 Market St", "1 Market St", LatLon(1.5, -2.0)),
            Place("3", "Cafe", "", LatLon(3.0, 4.0)),
        ), AppleMaps.places(answer, 10))
    }

    // Cut down from what is said about Tampa.
    private val tampa = JSONObject("""{"component":[
{"value":[{"entity":{"name":[{"stringValue":"Tampa"}]}}]},
{"value":[{"addressObject":{"locationAddress":"Hillsborough County\nFlorida\nUnited States"}}]},
{"value":[{"placeInfo":{"center":{"lat":27.947896,"lng":-82.457335}}}]},
{"value":[{"factoid":{"title":"Population","number":399700,"unit":"UNIT_TYPE_COUNT"}}]},
{"value":[{"factoid":{"title":"Elevation","number":14.6,"unit":"UNIT_TYPE_METERS"}}]},
{"value":[{"rating":{"score":4,"maxScore":5,"numRatingsUsedForScore":12}}]},
{"value":[{"containmentPlace":{"containmentLine":{"formatString":["City · {s:s}Florida, US{/s:s}"]}}}]},
{"value":[{"textBlock":{"title":"Wikipedia","text":"Tampa is a city.","attributionUrl":"https://en.wikipedia.org/wiki/Tampa"}}]},
{"value":[{"categorizedPhotos":{"categoryName":[{"stringValue":"Sights"}],"photo":[{"photo":{"photoVersion":[{"url":"https://example/600.jpg"}]},"attribution":{"displayName":"Getty Images"}}]}}]},
{"value":[{"placeCollection":{"displayTitle":[{"stringValue":"Tampa Essentials"}],"collectionId":{"shardedId":{"muid":"15","resultProviderId":9902}},"publisher":{"name":"Local Lists"},"photo":[{"photo":{"photoVersion":[{"url":"https://example/{w}x{h}{c}.{f}","urlType":"URL_TYPE_AMP_TEMPLATE"}]}}]}}]},
{"value":[{"placeCollection":"odd"}]}
]}""")

    @Test
    fun readsAllAboutAPlace() {
        val place = AppleMaps.details(tampa, "11", imperial = true)!!
        assertEquals("City · Florida, US", place.category)
        assertEquals(listOf("399,700", "48 ft"), place.facts.map { it.value })
        assertEquals(Rating("", 12, "4.0 / 5"), place.ratings.single())
        assertEquals("27.94790° N, 82.45734° W", place.coordinates)
        assertEquals(3, place.location.size)
        assertEquals("Tampa is a city.", place.about)
        assertEquals(PlacePhoto("Sights", "https://example/600.jpg", "Getty Images"), place.photos.single())
        assertEquals(Guide("Tampa Essentials", "Local Lists", "https://example/600x400bb.jpg",
            "https://maps.apple.com/guides?curated=15&_provider=9902"), place.guides.single())
        assertNull(AppleMaps.details(JSONObject(), "12", imperial = true))
    }

    private fun officeWith(components: String) = JSONObject(
        """{"component":[{"value":[{"entity":{"name":[{"stringValue":"Office"}]}}]}, $components]}""")

    @Test
    fun namesEachRating() {
        val place = AppleMaps.details(officeWith("""{"value":[
            {"rating":{"ratingType":"APPLE_RATING","score":67,"maxScore":100,"numRatingsUsedForScore":3}},
            {"rating":{"ratingType":"APPLE_RATING","score":33,"maxScore":100,"numRatingsUsedForScore":3,
              "appleRatingCategory":[{"locale":"en","stringValue":"Customer Service"}]}}]},
          {"attribution":{"displayName":"Tripadvisor"},"value":[
            {"rating":{"ratingType":"USER_RATING","score":4.4,"maxScore":5,"numRatingsUsedForScore":505}},
            {"rating":{"ratingType":"PRICE_RANGE","score":3,"maxScore":4,"currencySymbol":"$"}}]}"""), "7", false)!!
        assertEquals(listOf(Rating("", 3, "67%"), Rating("Customer Service", 3, "33%"),
            Rating("Tripadvisor", 505, "4.4 / 5")), place.ratings)
        assertEquals(listOf(Fact("Price", "$$$")), place.facts)
    }

    @Test
    fun readsWhatElseIsOnThePage() {
        val place = AppleMaps.details(officeWith("""
          {"value":[{"templatePlace":{"templateData":[
            {"mapsId":{"shardedId":{"muid":"8"}},"title":[{"stringValue":"Axis Bank"}],
              "footer":{"categoryData":{"categoryName":[{"stringValue":"Bank"}]}}},
            {"title":[{"stringValue":"Without an ID"}]}]}}]},
          {"value":[{"relatedPlace":{"type":"RELATED_PLACE_AT_POI"}}]},
          {"value":[{"amenities":{"amenityV2":[{"amenityPresent":true,"name":[{"stringValue":"Free Wi-Fi"}]},
            {"amenityPresent":false,"name":[{"stringValue":"Parking"}]}]}}]},
          {"value":[{"about":{"text":[{"stringValue":"We are an office."}]}}]},
          {"value":[{"actionData":{"actionTitle":[{"stringValue":"Menu"}],"actionLink":[{"link":[
            {"quickLinkParams":{"url":"https://example/menu"}}]}]}}]},
          {"value":[{"poiClaim":{"isClaimable":true,"claimUrl":"https://business.apple.com/?claimId=7"}}]}"""), "7", false)!!
        assertEquals(listOf(Nearby("8", "Axis Bank", "", "Bank")), place.nearby)
        assertTrue(place.sameAddress)
        assertEquals(listOf("Free Wi-Fi"), place.amenities)
        assertEquals("We are an office.", place.about)
        assertEquals(listOf(Link("Menu", "https://example/menu")), place.links)
        assertEquals("https://business.apple.com/?claimId=7", place.claimUrl)
        assertNull(place.hours)
    }

    // Open from 9 to 9, Monday to Saturday, in India.
    private fun officeHours() = AppleMaps.details(officeWith("""
        {"value":[{"businessHours":{"hoursType":"NORMAL","calendar":[
          {"daysIndex":[1,2,3,4,5,6],"timeRanges":[{"from":32400,"to":75600}]},
          {"daysIndex":[0],"timeRanges":[]}]}}]},
        {"value":[{"placeInfo":{"timezone":{"identifier":"Asia/Kolkata"}}}]}"""), "7", false)!!.hours!!

    private fun clock(seconds: Int) = "%02d:%02d".format(seconds / 3600, seconds / 60 % 60)

    private fun india(day: Int, hour: Int, minute: Int = 0) = java.time.ZonedDateTime.of(
        2026, 12, day, hour, minute, 0, 0, java.time.ZoneId.of("Asia/Kolkata")).toEpochSecond()

    @Test
    fun saysWhetherItIsOpen() {
        java.util.Locale.setDefault(java.util.Locale.US)
        val hours = officeHours()
        // The 27th of December 2026 is a Sunday.
        assertEquals(Hours.State(Hours.Kind.Closed, "Closed Today", "Opens Mon 09:00"), hours.state(india(27, 12), ::clock))
        assertEquals(Hours.State(Hours.Kind.Open, "Open", "Closes 21:00"), hours.state(india(28, 12), ::clock))
        assertEquals(Hours.State(Hours.Kind.Soon, "Closing Soon", "Closes 21:00"), hours.state(india(28, 20, 30), ::clock))
        assertEquals(Hours.State(Hours.Kind.Soon, "Opening Soon", "Opens 09:00"), hours.state(india(28, 8, 30), ::clock))
        assertEquals(Hours.State(Hours.Kind.Closed, "Closed", "Opens Tue 09:00"), hours.state(india(28, 22), ::clock))
        assertEquals(listOf("Sunday" to "Closed", "Mon – Sat" to "09:00 – 21:00"), Hours.rows(hours.usual, 0, ::clock))
    }

    @Test
    fun countsHoursPastMidnight() {
        val late = List(7) { listOf(Span(64800, Hours.DAY + 7200)) }
        val hours = Hours(Week(late), zone = "Asia/Kolkata")
        assertEquals(Hours.State(Hours.Kind.Open, "Open", "Closes 02:00"), hours.state(india(28, 0, 30), ::clock))
        val always = Hours(Week(List(7) { listOf(Span(0, Hours.DAY)) }), zone = "Asia/Kolkata")
        assertEquals("Open 24 Hours", always.state(india(28, 3), ::clock).text)
        // A holiday week takes the place of the usual one while it lasts.
        val shut = Week(List(7) { emptyList() }, india(28, 0)..india(29, 0))
        assertEquals("Closed Today", Hours(always.usual, shut, "Asia/Kolkata").state(india(28, 12), ::clock).text)
        assertEquals("Open 24 Hours", Hours(always.usual, shut, "Asia/Kolkata").state(india(20, 12), ::clock).text)
    }

    @Test
    fun readsTheAddressOfAPoint() {
        val one = """{"component":[
            {"value":[{"entity":{"name":[{"stringValue":"Mahatma Gandhi Road"}]}}]},
            {"value":[{"addressObject":{"shortAddress":"Mahatma Gandhi Road, Agra","formattedAddressLines":["Mahatma Gandhi Road","Agra, 282010"]}}]}
            ]}"""
        val found = AppleMaps.addressOf(JSONObject(one), LatLon(27.1767, 78.0081))!!
        assertEquals("Mahatma Gandhi Road, Agra", found.category)
        assertEquals(listOf("Mahatma Gandhi Road", "Agra, 282010"), found.location)
        assertEquals("27.17670° N, 78.00810° E", found.coordinates)
        assertNull(AppleMaps.addressOf(JSONObject(one.replace("addressObject", "other")), LatLon(0.0, 0.0)))
    }

    @Test
    fun readsCoordinates() {
        for (text in listOf("27.1767, 78.0081", "27.1767,78.0081", " 27.1767 78.0081 ", "27.1767; 78.0081", "(27.1767, 78.0081)",
            "27.1767° N, 78.0081° E", "27.1767N 78.0081E", "N27.1767 E78.0081", "78.0081 e, 27.1767 n", "geo:27.1767,78.0081?z=12",
            "27°10'36.12\"N 78°0'29.16\"E", "27° 10′ 36.12″ N, 78° 0′ 29.16″ E", "27°10'36.12\"N78°0'29.16\"E", "+27.1767, +78.0081")) {
            val at = Coordinates.read(text) ?: throw AssertionError("Nothing in $text")
            assertEquals(text, 27.1767, at.lat, 1e-6)
            assertEquals(text, 78.0081, at.lon, 1e-6)
        }
        assertEquals(LatLon(-33.5, -70.25), Coordinates.read("33.5 S 70.25 W"))
        assertEquals(LatLon(-33.5, -70.25), Coordinates.read("-33.5, -70.25"))
        assertEquals(LatLon(-0.5, -0.25), Coordinates.read("-0.5,-0.25"))
        assertEquals(LatLon(27.0, 78.0), Coordinates.read("27, 78"))
        assertEquals(LatLon(35.5, 139.5), Coordinates.read("139.5, 35.5"))
        for (text in listOf("", "27.1767", "27.1767,", "12 45", "110024", "24/7", "221B Baker Street", "17, Park Road", "95.0, 200.0",
            "120.5, 95.5", "1.5 N 2.5 S", "10 Downing", "27°61'N 78°E", "Sector 12, 45", "9876543210", "1, 2, 3"))
            assertNull(text, Coordinates.read(text))
        // What the app itself shows can be typed in again.
        assertEquals(LatLon(-27.1767, 78.0081), Coordinates.read(PlaceDetails.coordinates(-27.1767, 78.0081)))
    }

    @Test
    fun namesArrows() {
        for ((kind, side, want) in listOf(
            Triple("LEFT_TURN", "", "LEFT_TURN"), Triple("SLIGHT_RIGHT_TURN", "", "SLIGHT_RIGHT"),
            Triple("SHARP_LEFT_TURN", "", "SHARP_LEFT"), Triple("KEEP_RIGHT", "", "KEEP_RIGHT"),
            Triple("U_TURN", "", "U_TURN"), Triple("HIGHWAY_OFF_RAMP_LEFT", "RIGHT_SIDE", "RAMP_LEFT"),
            Triple("OFF_RAMP", "RIGHT_SIDE", "RAMP_RIGHT"), Triple("OFF_RAMP", "LEFT_SIDE", "RAMP_LEFT"),
            Triple("START_ROUTE", "", "STRAIGHT"), Triple("ARRIVE_AT_DESTINATION_LEFT", "", "ARRIVE"),
        )) assertEquals(kind, want, AppleMaps.arrow(kind, side))
    }

    @Test
    fun fillsInInstructions() {
        for ((command, want) in listOf(
            """{}""" to "",
            """{"formatString":["Take exit {n}"],"formatArgument":[{"token":"{n}","valInt1":2}]}""" to "Take exit 2",
            """{"formatString":["Onto {road}"],"formatArgument":[{"token":"{road}","stringSubstituteData":{"stringValue":"King St"}}]}""" to "Onto King St",
            """{"formatString":["Arrive {unknown} now"]}""" to "Arrive now",
        )) assertEquals(want, AppleMaps.command(JSONObject(command)))
    }

    @Test
    fun readsRoutesOfTwoLegs() {
        val answer = JSONObject("""{"waypointRoute":[{"transportType":"BICYCLE","distanceMeters":500,"traversalTimes":{"estimatedSeconds":90},
         "routeLeg":[
          {"routePlanningInfo":{"routePlanningDescription":{"routeDescription":{"formatString":["Mostly flat"]}}},
           "decodedPathLeg":[{"location":{"lat":1,"lng":2}},{"location":{"lat":3,"lng":4}}],
           "step":[{"maneuverType":"LEFT_TURN","stepEndPointIndex":1,"instructionSet":{"cyclingListInstruction":{"normalCommand":[{"formatString":["First"]}]}}}]},
          {"decodedPathLeg":[{"location":{"lat":5,"lng":6}},{"location":{"lat":7,"lng":8}}],
           "step":[{"maneuverType":"ARRIVE_AT_DESTINATION_LEFT","maneuverStartPointIndex":1,"instructionSet":{"drivingWalkingListInstruction":{"normalCommand":[{"formatString":["Second"]}]}}}]}]}]}""")
        val route = AppleMaps.routes(answer, "cycling").single()
        assertEquals("Mostly flat", route.note)
        assertEquals(500.0, route.meters, 0.0)
        assertEquals(listOf(1.0, 3.0, 5.0, 7.0), route.points.map { it.lat })
        assertEquals(listOf(Step(route.points[1].offset, "First", "LEFT_TURN"),
            Step(route.points[3].offset, "Second", "ARRIVE")), route.steps)
        // A cycling route is never passed off as one for driving.
        assertTrue(AppleMaps.routes(answer, "driving").isEmpty())
    }

    @Test
    fun asksForDirections() {
        fun options(mode: String) = readProto(
            Directions.request(LatLon(10.0, 20.0), LatLon(30.0, 40.0), mode, true, false, "en-US", "IN"))
            .first { it.number == 1 }.fields()
        // The way of travel, and what to keep off, which only matters in a car.
        assertEquals(0L, options("driving").first { it.number == 1 }.value)
        assertEquals(listOf(1L, 0L), options("driving").first { it.number == 17 }.fields().single().fields().map { it.value })
        assertEquals(2L, options("walking").first { it.number == 1 }.value)
        assertTrue(options("walking").none { it.number == 17 })
    }

    @Test
    fun readsTheAnswerAboutDirections() {
        // One run of two differences, eight bits each: (1, 2), then up and across.
        val bits = "000000000000000010" + "01000" + bits(1_000_000, 30) + bits(2_000_000, 30) +
            "00000001" + "11111111" + "00000010" + "00000010"
        val line = ByteArray((bits.length + 7) / 8) { i ->
            bits.drop(i * 8).take(8).padEnd(8, '0').toInt(2).toByte()
        }
        assertEquals(listOf(LatLon(1.0, 2.0), LatLon(1.000001, 1.999999), LatLon(1.000003, 2.000001)),
            Directions.points(line))
        val answer = Directions.answer(Pb().apply {
            int(1, 0)
            message(33) {
                message(2) {
                    message(2) {
                        int(2, 1)
                        int(7, 1)
                        message(33) {
                            message(7) {
                                message(2) {
                                    string(3, "Turn onto {road}")
                                    message(4) {
                                        string(1, "{road}")
                                        string(6, "King St")
                                    }
                                }
                            }
                        }
                    }
                    bytes(20, line)
                }
                int(7, 500)
                message(8) { int(1, 90) }
            }
        }.done())
        val route = AppleMaps.routes(answer, "driving").single()
        assertEquals(500.0, route.meters, 0.0)
        assertEquals(90, route.seconds)
        assertEquals(listOf(Step(route.points[1].offset, "Turn onto King St", "LEFT_TURN")), route.steps)
        // No way there is no failure.
        assertTrue(AppleMaps.routes(Directions.answer(Pb().apply { int(1, 20) }.done()), "driving").isEmpty())
        assertThrows(MapsException::class.java) { Directions.answer(Pb().apply { int(1, 1) }.done()) }
    }

    private fun bits(value: Int, width: Int) = Integer.toBinaryString(value).padStart(width, '0')

    @Test
    fun readsPlacesFromThePhoneServer() {
        val place = Dispatcher.places(readProto(Pb().apply {
            message(4) {
                int(1, -1L)
                message(4) {
                    int(1, 1)
                    message(8) {
                        message(1) {
                            message(10) { string(3, "Cafe") }
                            message(25) {
                                message(1) {
                                    int(1, 6)
                                    int(2, 226)
                                }
                            }
                        }
                    }
                }
                message(4) {
                    int(1, 2)
                    message(8) {
                        message(2) {
                            message(1) {
                                double(1, 3.0)
                                double(2, 4.0)
                            }
                        }
                    }
                }
                message(4) {
                    int(1, 5)
                    message(8) {
                        message(5) {
                            message(1) {
                                message(3) {
                                    string(11, "1 King St")
                                    string(11, "Pune")
                                    string(11, "India")
                                }
                            }
                        }
                    }
                }
                message(4) {
                    int(1, 64)
                    message(8) {
                        message(64) {
                            message(1) {
                                int(1, 1)
                                int(1, 0)
                                message(2) {
                                    int(1, 3600)
                                    int(2, 7200)
                                }
                            }
                        }
                    }
                }
            }
        }.done())).single()
        val found = AppleMaps.places(JSONObject().put("mapsResult",
            org.json.JSONArray().put(JSONObject().put("place", place))), 5).single()
        assertEquals("18446744073709551615", found.id)
        assertEquals("Cafe", found.name)
        assertEquals("1 King St, Pune", found.address)
        assertEquals(LatLon(3.0, 4.0), found.location)
        assertEquals("6:226,82:1,89:2", found.icon)
        val details = AppleMaps.details(place, found.id, false)!!
        assertEquals(List(7) { listOf(Span(3600, 7200)) }, details.hours!!.usual.days)
    }

    @Test
    fun readsBackupRoutes() {
        assertEquals(LatLon(38.5, -120.2), OpenRoutes.polyline("_izlhA~rlgdF").single())
        val route = OpenRoutes.parse(JSONObject("""{"trip":{"summary":{"length":1.5,"time":90.4},"legs":[{
            "shape":"_izlhA~rlgdF_{geC~ywl@","maneuvers":[
            {"type":15,"begin_shape_index":0,"instruction":"Turn left","street_names":["Short St"],"length":0.1},
            {"type":4,"begin_shape_index":1,"instruction":"Arrive","street_names":["Long St"],"length":1.4}]}]}}""")).single()
        assertEquals("Long St", route.name)
        assertEquals(1500.0, route.meters, 0.0)
        assertEquals(90, route.seconds)
        assertEquals(listOf("LEFT_TURN", "ARRIVE"), route.steps.map { it.type })
        assertTrue("OpenStreetMap" in route.note)
        val request = OpenRoutes.request(LatLon(1.0, 2.0), LatLon(3.0, 4.0), "driving", true, false, "en-US")
        assertEquals(0, request.getJSONObject("costing_options").getJSONObject("auto").getInt("use_tolls"))
    }

    @Test
    fun readsTheMapKey() {
        val key = MapKey.parse("""{"accessKey":"1_x","expiresInSeconds":1800,"countryCode":"IN","tileSources":[
            {"tileSource":"satellite","path":"/tile?style=7&v=10491"},{"tileSource":"standard","path":"/vtile?v=2612243&z={z}"}]}""", 5_000)
        assertEquals(listOf("1_x", "2612243", "10491", "IN"), listOf(key.key, key.mapVersion, key.imageryVersion, key.country))
        assertEquals(1_805_000, key.until)
    }

    @Test
    fun writesLengths() {
        assertEquals("1.7 mi", PlaceDetails.factValue(2.73741, "kilometers", true))
        assertEquals("35 km", PlaceDetails.factValue(35.0, "kilometers", false))
    }

    @Test
    fun findsTheDiscInAnIcon() {
        val pixels = IntArray(82 * 82)
        for (y in 6..55) for (x in 16..65) pixels[y * 82 + x] = 0xff shl 24
        assertEquals(listOf(16, 6, 50), discIn(pixels, 82).toList())
        assertEquals(listOf(0, 0, 82), discIn(IntArray(82 * 82), 82).toList())
    }

    @Test
    fun makesIconsFlat() {
        // A white square on Apple's shaded orange.
        val pixels = IntArray(82 * 82)
        for (y in 6..55) for (x in 16..65) pixels[y * 82 + x] =
            if (x in 34..47 && y in 24..37) -1 else (0xff shl 24) or 0xfc7c21 + (y - 31)
        val day = flatIcon(pixels, 82, 100, false)!!
        assertEquals(0xffff9b3b.toInt(), day[10 * 100 + 50])
        assertEquals(0xffff9b3b.toInt(), day[85 * 100 + 50])
        assertEquals(-1, day[50 * 100 + 50])
        val night = flatIcon(pixels, 82, 100, true)!!
        assertEquals(listOf(0xfff6883d.toInt(), 0xff0d0d16.toInt()), listOf(night[50 * 100 + 10], night[50 * 100 + 50]))
        assertEquals(null, flatIcon(IntArray(183 * 183), 183, 100, false))
    }
}
