package com.example.map

/**
 * Generates bespoke NOCTURNE Swiss-Utility Light and Dark MapLibre GL Style v8 JSON documents
 * backed directly by OpenFreeMap's OpenMapTiles vector tile source and Noto Sans font glyphs.
 *
 * Pure Kotlin serialization ensures identical execution on Android devices and plain JVM unit tests.
 */
object NocturneMapStyles {
    const val OPENFREEMAP_VECTOR_TILEJSON_URL = "https://tiles.openfreemap.org/planet"
    const val OPENFREEMAP_GLYPHS_URL = "https://tiles.openfreemap.org/fonts/{fontstack}/{range}.pbf"
    const val OPENFREEMAP_SPRITE_URL = "https://tiles.openfreemap.org/sprites/ofm_f384/ofm"

    fun buildStyleJson(
        isDark: Boolean,
        tileJsonUrl: String = OPENFREEMAP_VECTOR_TILEJSON_URL,
        glyphsUrl: String = OPENFREEMAP_GLYPHS_URL,
        spriteUrl: String = OPENFREEMAP_SPRITE_URL
    ): String {
        return if (isDark) {
            buildPaletteStyleJson(
                name = "nocturne-navigation-dark",
                tileJsonUrl = tileJsonUrl,
                glyphsUrl = glyphsUrl,
                spriteUrl = spriteUrl,
                palette = DarkMapPalette
            )
        } else {
            buildPaletteStyleJson(
                name = "nocturne-navigation-light",
                tileJsonUrl = tileJsonUrl,
                glyphsUrl = glyphsUrl,
                spriteUrl = spriteUrl,
                palette = LightMapPalette
            )
        }
    }

    private data class BasemapPalette(
        val land: String,
        val urbanArea: String,
        val wood: String,
        val grass: String,
        val park: String,
        val hospital: String,
        val school: String,
        val sand: String,
        val water: String,
        val waterway: String,
        val aerowayFill: String,
        val aerowayRunway: String,
        val buildingFill: String,
        val buildingOutline: String,
        val boundaryCountry: String,
        val boundaryState: String,
        val path: String,
        val serviceRoad: String,
        val minorCasing: String,
        val minorFill: String,
        val secondaryCasing: String,
        val secondaryFill: String,
        val primaryCasing: String,
        val primaryFill: String,
        val motorwayCasing: String,
        val motorwayFill: String,
        val railBase: String,
        val railHatch: String,
        val labelHalo: String,
        val labelCountry: String,
        val labelCity: String,
        val labelTown: String,
        val labelSuburb: String,
        val labelRoad: String,
        val labelMajorRoad: String,
        val labelWater: String
    )

    private val LightMapPalette = BasemapPalette(
        land = "#F3F6F9",
        urbanArea = "#EAEFF4",
        wood = "#DCEAD6",
        grass = "#E4EFE0",
        park = "#D6E8CE",
        hospital = "#F4EAEA",
        school = "#F2EFE3",
        sand = "#F2ECE0",
        water = "#B9D7F2",
        waterway = "#A6CCEE",
        aerowayFill = "#E5EBF2",
        aerowayRunway = "#CBD5E1",
        buildingFill = "#E2E8F0",
        buildingOutline = "#CED8E5",
        boundaryCountry = "#94A3B8",
        boundaryState = "#B6C4D4",
        path = "#C5D0DC",
        serviceRoad = "#FAFBFD",
        minorCasing = "#D2DBE5",
        minorFill = "#FFFFFF",
        secondaryCasing = "#BFCAD8",
        secondaryFill = "#FFFFFF",
        primaryCasing = "#D3B982",
        primaryFill = "#FFF6DC",
        motorwayCasing = "#CA9C42",
        motorwayFill = "#FDE5A2",
        railBase = "#9AAAB9",
        railHatch = "#EDF2F7",
        labelHalo = "rgba(255,255,255,0.92)",
        labelCountry = "#475569",
        labelCity = "#17212B",
        labelTown = "#293847",
        labelSuburb = "#5B6B80",
        labelRoad = "#475569",
        labelMajorRoad = "#1E293B",
        labelWater = "#4C759E"
    )

    private val DarkMapPalette = BasemapPalette(
        land = "#101E2E",
        urbanArea = "#142437",
        wood = "#112824",
        grass = "#132B26",
        park = "#14302A",
        hospital = "#1C2436",
        school = "#1B2838",
        sand = "#1E262E",
        water = "#081524",
        waterway = "#0B1E33",
        aerowayFill = "#15283C",
        aerowayRunway = "#243F5A",
        buildingFill = "#172B40",
        buildingOutline = "#213B55",
        boundaryCountry = "#385675",
        boundaryState = "#28425E",
        path = "#29435E",
        serviceRoad = "#1A3047",
        minorCasing = "#0D1826",
        minorFill = "#203954",
        secondaryCasing = "#0E1C2B",
        secondaryFill = "#294869",
        primaryCasing = "#112033",
        primaryFill = "#355C84",
        motorwayCasing = "#14273D",
        motorwayFill = "#46739F",
        railBase = "#385673",
        railHatch = "#122334",
        labelHalo = "rgba(10,21,34,0.90)",
        labelCountry = "#8CA2B8",
        labelCity = "#E8EEF4",
        labelTown = "#CFDCE8",
        labelSuburb = "#93A7BC",
        labelRoad = "#9DB0C4",
        labelMajorRoad = "#DCE6F0",
        labelWater = "#5E8DBD"
    )

    private fun buildPaletteStyleJson(
        name: String,
        tileJsonUrl: String,
        glyphsUrl: String,
        spriteUrl: String,
        palette: BasemapPalette
    ): String {
        val styleMap = linkedMapOf<String, Any?>(
            "version" to 8,
            "name" to name,
            "sprite" to spriteUrl,
            "glyphs" to glyphsUrl,
            "sources" to linkedMapOf(
                "openmaptiles" to linkedMapOf(
                    "type" to "vector",
                    "url" to tileJsonUrl
                )
            ),
            "layers" to buildLayers(palette)
        )
        return toJson(styleMap)
    }

    private fun buildLayers(p: BasemapPalette): List<Map<String, Any?>> = listOf(
        // 1. Land background
        linkedMapOf(
            "id" to "background",
            "type" to "background",
            "paint" to linkedMapOf("background-color" to p.land)
        ),

        // 2. Urban / residential / civic areas
        fillLayer("landuse_residential", "landuse", eq("class", "residential"), p.urbanArea, maxZoom = 13),
        fillLayer("landuse_hospital", "landuse", eq("class", "hospital"), p.hospital, minZoom = 11),
        fillLayer("landuse_school", "landuse", inClass("school", "university", "college"), p.school, minZoom = 12),

        // 3. Parks, woods, green areas
        fillLayer("landcover_sand", "landcover", eq("class", "sand"), p.sand, minZoom = 8),
        fillLayer("landcover_wood", "landcover", eq("class", "wood"), p.wood, minZoom = 7),
        fillLayer("landcover_grass", "landcover", eq("class", "grass"), p.grass, minZoom = 9),
        fillLayer("park", "park", polyFilter(), p.park, fillOpacity = 0.85),

        // 4. Rivers & water bodies
        lineLayer(
            id = "waterway_river",
            sourceLayer = "waterway",
            filter = listOf("all", eq("class", "river"), neq("brunnel", "tunnel")),
            lineColor = p.waterway,
            lineWidth = zoomWidth(8 to 1.0, 14 to 3.5, 18 to 8.0)
        ),
        lineLayer(
            id = "waterway_other",
            sourceLayer = "waterway",
            filter = listOf("all", neq("class", "river"), neq("brunnel", "tunnel")),
            lineColor = p.waterway,
            lineWidth = zoomWidth(12 to 0.7, 16 to 2.0),
            minZoom = 12
        ),
        fillLayer("water", "water", listOf("all", polyFilter(), neq("brunnel", "tunnel")), p.water),

        // 5. Airports
        fillLayer("aeroway_fill", "aeroway", polyFilter(), p.aerowayFill, minZoom = 10),
        lineLayer(
            id = "aeroway_runway",
            sourceLayer = "aeroway",
            filter = eq("class", "runway"),
            lineColor = p.aerowayRunway,
            lineWidth = zoomWidth(11 to 2.0, 15 to 9.0),
            minZoom = 11
        ),

        // 6. Buildings
        fillLayer(
            id = "building",
            sourceLayer = "building",
            filter = polyFilter(),
            fillColor = p.buildingFill,
            outlineColor = p.buildingOutline,
            fillOpacity = 0.85,
            minZoom = 13
        ),

        // 7. Administrative boundaries
        lineLayer(
            id = "boundary_state",
            sourceLayer = "boundary",
            filter = listOf("all", eq("admin_level", 4), neq("maritime", 1)),
            lineColor = p.boundaryState,
            lineWidth = zoomWidth(4 to 0.6, 10 to 1.2),
            dashArray = listOf(3.0, 2.0),
            minZoom = 4
        ),
        lineLayer(
            id = "boundary_country",
            sourceLayer = "boundary",
            filter = listOf("all", eq("admin_level", 2), neq("maritime", 1)),
            lineColor = p.boundaryCountry,
            lineWidth = zoomWidth(2 to 0.8, 8 to 1.8)
        ),

        // 8. Pedestrian paths & service roads
        lineLayer(
            id = "road_path_pedestrian",
            sourceLayer = "transportation",
            filter = inClass("path", "pedestrian", "track"),
            lineColor = p.path,
            lineWidth = zoomWidth(13 to 0.8, 17 to 2.2),
            dashArray = listOf(2.0, 2.0),
            minZoom = 13
        ),
        lineLayer(
            id = "road_service",
            sourceLayer = "transportation",
            filter = eq("class", "service"),
            lineColor = p.serviceRoad,
            lineWidth = zoomWidth(13 to 1.2, 17 to 4.0),
            minZoom = 13
        ),

        // 9. Residential & minor streets
        lineLayer(
            id = "road_minor_casing",
            sourceLayer = "transportation",
            filter = inClass("minor"),
            lineColor = p.minorCasing,
            lineWidth = zoomWidth(11 to 1.6, 14 to 4.5, 17 to 10.5),
            minZoom = 11
        ),
        lineLayer(
            id = "road_minor",
            sourceLayer = "transportation",
            filter = inClass("minor"),
            lineColor = p.minorFill,
            lineWidth = zoomWidth(11 to 0.9, 14 to 3.0, 17 to 8.5),
            minZoom = 11
        ),

        // 10. Secondary & tertiary roads
        lineLayer(
            id = "road_secondary_tertiary_casing",
            sourceLayer = "transportation",
            filter = inClass("secondary", "tertiary"),
            lineColor = p.secondaryCasing,
            lineWidth = zoomWidth(9 to 1.8, 13 to 5.5, 17 to 13.5),
            minZoom = 9
        ),
        lineLayer(
            id = "road_secondary_tertiary",
            sourceLayer = "transportation",
            filter = inClass("secondary", "tertiary"),
            lineColor = p.secondaryFill,
            lineWidth = zoomWidth(9 to 1.0, 13 to 3.8, 17 to 11.0),
            minZoom = 9
        ),

        // 11. Trunk & primary highways
        lineLayer(
            id = "road_trunk_primary_casing",
            sourceLayer = "transportation",
            filter = inClass("trunk", "primary"),
            lineColor = p.primaryCasing,
            lineWidth = zoomWidth(6 to 1.8, 12 to 6.5, 17 to 16.0),
            minZoom = 6
        ),
        lineLayer(
            id = "road_trunk_primary",
            sourceLayer = "transportation",
            filter = inClass("trunk", "primary"),
            lineColor = p.primaryFill,
            lineWidth = zoomWidth(6 to 1.1, 12 to 4.6, 17 to 13.0),
            minZoom = 6
        ),

        // 12. Motorways & expressways
        lineLayer(
            id = "road_motorway_casing",
            sourceLayer = "transportation",
            filter = inClass("motorway", "motorway_link"),
            lineColor = p.motorwayCasing,
            lineWidth = zoomWidth(5 to 2.2, 11 to 7.0, 17 to 18.0),
            minZoom = 5
        ),
        lineLayer(
            id = "road_motorway",
            sourceLayer = "transportation",
            filter = inClass("motorway", "motorway_link"),
            lineColor = p.motorwayFill,
            lineWidth = zoomWidth(5 to 1.3, 11 to 4.8, 17 to 15.0),
            minZoom = 5
        ),

        // 13. Railways (visually distinct from roads)
        lineLayer(
            id = "railway_base",
            sourceLayer = "transportation",
            filter = inClass("rail", "transit"),
            lineColor = p.railBase,
            lineWidth = zoomWidth(9 to 1.2, 15 to 2.8),
            minZoom = 9
        ),
        lineLayer(
            id = "railway_hatch",
            sourceLayer = "transportation",
            filter = inClass("rail", "transit"),
            lineColor = p.railHatch,
            lineWidth = zoomWidth(10 to 0.8, 15 to 1.8),
            dashArray = listOf(2.5, 2.5),
            minZoom = 10
        ),

        // 14. Water labels
        symbolLayer(
            id = "water_name_label",
            sourceLayer = "water_name",
            font = "Noto Sans Italic",
            textSize = zoomWidth(8 to 10.5, 14 to 13.0),
            textColor = p.labelWater,
            haloColor = p.labelHalo,
            minZoom = 8
        ),

        // 15. Road name labels
        roadLabelLayer(
            id = "road_label_minor",
            sourceLayer = "transportation_name",
            filter = inClass("minor", "secondary", "tertiary"),
            textColor = p.labelRoad,
            haloColor = p.labelHalo,
            textSize = zoomWidth(13 to 10.0, 17 to 12.5),
            minZoom = 13
        ),
        roadLabelLayer(
            id = "road_label_major",
            sourceLayer = "transportation_name",
            filter = inClass("motorway", "trunk", "primary"),
            textColor = p.labelMajorRoad,
            haloColor = p.labelHalo,
            textSize = zoomWidth(10 to 10.5, 16 to 13.5),
            minZoom = 10
        ),

        // 16. Geographic place hierarchy
        placeLabelLayer(
            id = "place_neighbourhood_suburb",
            filter = inClass("neighbourhood", "suburb", "quarter"),
            font = "Noto Sans Regular",
            textSize = zoomWidth(11 to 10.5, 15 to 13.0),
            textColor = p.labelSuburb,
            haloColor = p.labelHalo,
            minZoom = 11,
            textTransform = "uppercase"
        ),
        placeLabelLayer(
            id = "place_town_village",
            filter = inClass("town", "village"),
            font = "Noto Sans Bold",
            textSize = zoomWidth(8 to 11.0, 14 to 15.0),
            textColor = p.labelTown,
            haloColor = p.labelHalo,
            minZoom = 8
        ),
        placeLabelLayer(
            id = "place_city",
            filter = eq("class", "city"),
            font = "Noto Sans Bold",
            textSize = zoomWidth(5 to 12.5, 12 to 18.0),
            textColor = p.labelCity,
            haloColor = p.labelHalo,
            minZoom = 4
        ),
        placeLabelLayer(
            id = "place_country",
            filter = eq("class", "country"),
            font = "Noto Sans Bold",
            textSize = zoomWidth(2 to 11.0, 6 to 14.0),
            textColor = p.labelCountry,
            haloColor = p.labelHalo,
            minZoom = 2,
            maxZoom = 8,
            textTransform = "uppercase"
        )
    )

    private fun polyFilter(): List<Any> = listOf(
        "match",
        listOf("geometry-type"),
        listOf("MultiPolygon", "Polygon"),
        true,
        false
    )

    private fun eq(prop: String, value: Any): List<Any> =
        listOf("==", listOf("get", prop), value)

    private fun neq(prop: String, value: Any): List<Any> =
        listOf("!=", listOf("get", prop), value)

    private fun inClass(vararg values: String): List<Any> =
        listOf("match", listOf("get", "class"), values.toList(), true, false)

    private fun zoomWidth(vararg stops: Pair<Int, Double>): List<Any> = buildList {
        add("interpolate")
        add(listOf("linear"))
        add(listOf("zoom"))
        stops.forEach { (z, w) ->
            add(z)
            add(w)
        }
    }

    private fun fillLayer(
        id: String,
        sourceLayer: String,
        filter: List<Any>? = null,
        fillColor: String,
        outlineColor: String? = null,
        fillOpacity: Double = 1.0,
        minZoom: Int? = null,
        maxZoom: Int? = null
    ): Map<String, Any?> = linkedMapOf<String, Any?>(
        "id" to id,
        "type" to "fill",
        "source" to "openmaptiles",
        "source-layer" to sourceLayer
    ).apply {
        if (filter != null) put("filter", filter)
        if (minZoom != null) put("minzoom", minZoom)
        if (maxZoom != null) put("maxzoom", maxZoom)
        put(
            "paint",
            linkedMapOf<String, Any?>(
                "fill-color" to fillColor,
                "fill-opacity" to fillOpacity
            ).apply {
                if (outlineColor != null) put("fill-outline-color", outlineColor)
            }
        )
    }

    private fun lineLayer(
        id: String,
        sourceLayer: String,
        filter: List<Any>? = null,
        lineColor: String,
        lineWidth: List<Any>,
        dashArray: List<Double>? = null,
        minZoom: Int? = null
    ): Map<String, Any?> = linkedMapOf<String, Any?>(
        "id" to id,
        "type" to "line",
        "source" to "openmaptiles",
        "source-layer" to sourceLayer
    ).apply {
        if (filter != null) put("filter", filter)
        if (minZoom != null) put("minzoom", minZoom)
        put(
            "layout",
            linkedMapOf(
                "line-cap" to if (dashArray != null) "butt" else "round",
                "line-join" to "round"
            )
        )
        put(
            "paint",
            linkedMapOf<String, Any?>(
                "line-color" to lineColor,
                "line-width" to lineWidth
            ).apply {
                if (dashArray != null) put("line-dasharray", dashArray)
            }
        )
    }

    private fun nameExpression(): List<Any> = listOf(
        "coalesce",
        listOf("get", "name_en"),
        listOf("get", "name:latin"),
        listOf("get", "name")
    )

    private fun symbolLayer(
        id: String,
        sourceLayer: String,
        font: String,
        textSize: List<Any>,
        textColor: String,
        haloColor: String,
        minZoom: Int? = null
    ): Map<String, Any?> = linkedMapOf<String, Any?>(
        "id" to id,
        "type" to "symbol",
        "source" to "openmaptiles",
        "source-layer" to sourceLayer
    ).apply {
        if (minZoom != null) put("minzoom", minZoom)
        put(
            "layout",
            linkedMapOf(
                "text-field" to nameExpression(),
                "text-font" to listOf(font),
                "text-size" to textSize,
                "text-max-width" to 7
            )
        )
        put(
            "paint",
            linkedMapOf(
                "text-color" to textColor,
                "text-halo-color" to haloColor,
                "text-halo-width" to 1.5
            )
        )
    }

    private fun roadLabelLayer(
        id: String,
        sourceLayer: String,
        filter: List<Any>,
        textColor: String,
        haloColor: String,
        textSize: List<Any>,
        minZoom: Int
    ): Map<String, Any?> = linkedMapOf(
        "id" to id,
        "type" to "symbol",
        "source" to "openmaptiles",
        "source-layer" to sourceLayer,
        "filter" to filter,
        "minzoom" to minZoom,
        "layout" to linkedMapOf(
            "symbol-placement" to "line",
            "symbol-spacing" to 320,
            "text-field" to nameExpression(),
            "text-font" to listOf("Noto Sans Regular"),
            "text-size" to textSize,
            "text-rotation-alignment" to "map"
        ),
        "paint" to linkedMapOf(
            "text-color" to textColor,
            "text-halo-color" to haloColor,
            "text-halo-width" to 1.8
        )
    )

    private fun placeLabelLayer(
        id: String,
        filter: List<Any>,
        font: String,
        textSize: List<Any>,
        textColor: String,
        haloColor: String,
        minZoom: Int,
        maxZoom: Int? = null,
        textTransform: String? = null
    ): Map<String, Any?> = linkedMapOf<String, Any?>(
        "id" to id,
        "type" to "symbol",
        "source" to "openmaptiles",
        "source-layer" to "place",
        "filter" to filter,
        "minzoom" to minZoom
    ).apply {
        if (maxZoom != null) put("maxzoom", maxZoom)
        put(
            "layout",
            linkedMapOf<String, Any?>(
                "text-field" to nameExpression(),
                "text-font" to listOf(font),
                "text-size" to textSize,
                "text-max-width" to 8,
                "text-padding" to 6
            ).apply {
                if (textTransform != null) {
                    put("text-transform", textTransform)
                    put("text-letter-spacing", 0.08)
                }
            }
        )
        put(
            "paint",
            linkedMapOf(
                "text-color" to textColor,
                "text-halo-color" to haloColor,
                "text-halo-width" to 1.8
            )
        )
    }

    private fun toJson(value: Any?): String = buildString {
        appendJson(value, this)
    }

    private fun appendJson(value: Any?, sb: StringBuilder) {
        when (value) {
            null -> sb.append("null")
            is Boolean, is Number -> sb.append(value.toString())
            is String -> {
                sb.append('"')
                for (ch in value) {
                    when (ch) {
                        '"' -> sb.append("\\\"")
                        '\\' -> sb.append("\\\\")
                        '\n' -> sb.append("\\n")
                        '\r' -> sb.append("\\r")
                        '\t' -> sb.append("\\t")
                        else -> sb.append(ch)
                    }
                }
                sb.append('"')
            }
            is Map<*, *> -> {
                sb.append('{')
                var first = true
                for ((k, v) in value) {
                    if (!first) sb.append(',')
                    first = false
                    appendJson(k?.toString() ?: "", sb)
                    sb.append(':')
                    appendJson(v, sb)
                }
                sb.append('}')
            }
            is Iterable<*> -> {
                sb.append('[')
                var first = true
                for (item in value) {
                    if (!first) sb.append(',')
                    first = false
                    appendJson(item, sb)
                }
                sb.append(']')
            }
            else -> appendJson(value.toString(), sb)
        }
    }
}
