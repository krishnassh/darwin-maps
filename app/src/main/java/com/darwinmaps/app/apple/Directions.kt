package com.darwinmaps.app.apple

import com.darwinmaps.app.LatLon
import com.darwinmaps.app.MapsException
import com.darwinmaps.app.objects
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject

private const val DRIVING = 0
private const val WALKING = 2
private const val CYCLING = 3
private const val NO_ROUTE = 20L

private val TRANSPORT = mapOf(DRIVING to "AUTOMOBILE", WALKING to "WALKING", CYCLING to "BICYCLE")

/** What Apple calls its turns, by their numbers. */
private val MANEUVERS = mapOf(
    1 to "LEFT_TURN", 2 to "RIGHT_TURN", 3 to "STRAIGHT_AHEAD", 4 to "U_TURN", 5 to "FOLLOW_ROAD",
    6 to "ENTER_ROUNDABOUT", 7 to "EXIT_ROUNDABOUT", 11 to "OFF_RAMP", 12 to "ON_RAMP",
    16 to "ARRIVE_END_OF_NAVIGATION", 17 to "START_ROUTE", 18 to "ARRIVE_AT_DESTINATION", 20 to "KEEP_LEFT",
    21 to "KEEP_RIGHT", 27 to "LEFT_TURN_AT_END", 28 to "RIGHT_TURN_AT_END", 29 to "HIGHWAY_OFF_RAMP_LEFT",
    30 to "HIGHWAY_OFF_RAMP_RIGHT", 33 to "ARRIVE_AT_DESTINATION_LEFT", 34 to "ARRIVE_AT_DESTINATION_RIGHT",
    39 to "ARRIVE_END_OF_DIRECTIONS", 60 to "SHARP_LEFT_TURN", 61 to "SHARP_RIGHT_TURN", 62 to "SLIGHT_LEFT_TURN",
    63 to "SLIGHT_RIGHT_TURN", 65 to "CHANGE_HIGHWAY_LEFT", 66 to "CHANGE_HIGHWAY_RIGHT",
)

private val ROUTES = ProtoSchema("""
    Way 3=transportType:i 4=drivingSide:i 6=name*:Name 7=distanceMeters:i 8=traversalTimes:Times 10=routePlanningInfo:Planning
    Name 1=name:s
    Times 1=estimatedSeconds:i
    Planning 1=routePlanningDescription:Description
    Description 4=routeDescription:Format
    Leg 2=step*:Step
    Step 2=maneuverEndBasicIndex:i 7=maneuverType:i 33=instructionSet:Instructions
    Instructions 7=drivingWalkingListInstruction:Instruction
    Instruction 2=normalCommand*:Format
    Format 3=formatString*:s 4=formatArgument*:Argument
    Argument 1=token:s 3=valInt1:i 6=valString:s
""")

/** The server that the iPhone's Maps app gets its directions from. */
class Directions(
    private val http: OkHttpClient,
    private val language: String,
    private val region: String,
    private val url: String = "https://gsp-ssl.ls.apple.com/directions.arpc",
) {
    /** The routes, in the shape the web page had them. */
    suspend fun ask(from: LatLon, to: LatLon, mode: String, avoidTolls: Boolean, avoidHighways: Boolean): JSONObject {
        val country = region.ifEmpty { "US" }
        val body = request(from, to, mode, avoidTolls, avoidHighways, language, country)
        return answer(http.arpc(url, "${language}_$country", 44, "directions", body))
    }

    companion object {
        fun request(
            from: LatLon, to: LatLon, mode: String, avoidTolls: Boolean, avoidHighways: Boolean,
            language: String, region: String,
        ): ByteArray {
            val transport = when (mode) { "walking" -> WALKING; "cycling" -> CYCLING; else -> DRIVING }
            return Pb().apply {
                for (end in listOf(from, to)) message(22) {
                    int(1, 4) // A point, rather than a place.
                    message(4) {
                        message(1) {
                            message(1) {
                                double(1, end.lat)
                                double(2, end.lon)
                            }
                        }
                    }
                }
                message(1) {
                    int(1, transport)
                    int(3, 1) // Turns, lanes and the line.
                    int(4, 1)
                    int(6, 1)
                    int(7, 1)
                    int(8, 3) // With the traffic as it is now.
                    if (transport == DRIVING && (avoidTolls || avoidHighways)) message(17) {
                        message(6) {
                            int(1, if (avoidTolls) 1 else 0)
                            int(2, if (avoidHighways) 1 else 0)
                        }
                    }
                    for (context in listOf(2, 1, 4)) int(20, context)
                }
                int(3, 3) // Up to three routes.
                // What the answer may hold. Without these there are no words for the turns.
                message(9) {
                    string(1, "1.0")
                    string(2, "2972.31.6.17.141")
                    string(3, "iPhone17,1")
                    int(4, 81)
                    string(6, language)
                    string(11, region)
                    int(10, 19)
                    message(16) {
                        int(1, 1)
                        int(2, 1)
                        int(3, 1)
                    }
                    int(21, 1)
                    int(26, 4)
                    int(37, 1)
                }
            }.done()
        }

        fun answer(bytes: ByteArray): JSONObject {
            val fields = readProto(bytes)
            val status = fields.firstOrNull { it.number == 1 }?.value ?: 0
            if (status == NO_ROUTE) return JSONObject()
            if (status != 0L) throw MapsException("Apple Maps has no directions to give right now")
            val ways = JSONArray()
            for (field in fields) if (field.number == 33 && field.wire == 2) ways.put(way(field.fields()))
            return JSONObject().put("waypointRoute", ways)
        }

        private fun way(fields: List<PbField>): JSONObject {
            val way = ROUTES.read("Way", fields)
            way.put("transportType", TRANSPORT[way.optInt("transportType")].orEmpty())
            way.put("drivingSide", if (way.optInt("drivingSide") == 1) "LEFT_SIDE" else "RIGHT_SIDE")
            val legs = JSONArray()
            for (field in fields) {
                if (field.number != 2 || field.wire != 2) continue
                val inner = field.fields()
                val leg = ROUTES.read("Leg", inner)
                val line = JSONArray()
                inner.firstOrNull { it.number == 20 && it.wire == 2 }?.let {
                    for (at in points(it.data.copyOfRange(it.from, it.to))) {
                        line.put(JSONObject().put("location", JSONObject().put("lat", at.lat).put("lng", at.lon)))
                    }
                }
                for (step in leg.optJSONArray("step").objects()) {
                    step.put("maneuverType", MANEUVERS[step.optInt("maneuverType")].orEmpty())
                    // The turn is made where the step ends.
                    step.put("maneuverStartPointIndex", step.optInt("maneuverEndBasicIndex"))
                    val commands = step.optJSONObject("instructionSet")?.optJSONObject("drivingWalkingListInstruction")
                        ?.optJSONArray("normalCommand").objects()
                    for (argument in commands.flatMap { it.optJSONArray("formatArgument").objects() }) {
                        if (argument.has("valString")) argument.put("stringSubstituteData",
                            JSONObject().put("stringValue", argument.getString("valString")))
                    }
                }
                legs.put(leg.put("decodedPathLeg", line))
            }
            return way.put("routeLeg", legs)
        }

        /**
         * The line of a route, packed into bits: runs of a count, the width of each difference, the
         * first point, and then the differences, all in millionths of a degree.
         */
        fun points(packed: ByteArray): List<LatLon> {
            var at = 0
            fun read(bits: Int): Long {
                var value = 0L
                repeat(bits) {
                    value = value shl 1 or (packed[at ushr 3].toLong() shr (7 - (at and 7)) and 1)
                    at++
                }
                return value
            }
            fun signed(bits: Int) = if (bits == 0) 0L else read(bits) shl (64 - bits) shr (64 - bits)
            val line = ArrayList<LatLon>()
            val end = packed.size * 8
            while (end - at > 82) {
                val count = read(18).toInt()
                val width = read(5).toInt()
                var lat = signed(30)
                var lon = signed(30)
                line += LatLon(lat / 1e6, lon / 1e6)
                if (count.toLong() * width * 2 > end - at) throw MapsException("Apple Maps sent a broken route")
                repeat(count) {
                    lat += signed(width)
                    lon += signed(width)
                    line += LatLon(lat / 1e6, lon / 1e6)
                }
            }
            return line
        }
    }
}
