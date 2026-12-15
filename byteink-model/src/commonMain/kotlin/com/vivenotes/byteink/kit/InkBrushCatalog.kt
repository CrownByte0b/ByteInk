package com.vivenotes.byteink.kit

/** Shared, pinned storage/brush rules. Backends construct the real Ink family from this definition. */
public object InkBrushCatalog {
    public const val MARKER: String = "marker"
    public const val PRESSURE_PEN: String = "pressure-pen"
    public const val DASHED_LINE: String = "dashed-line"
    public const val HIGHLIGHTER: String = "highlighter"
    public const val BRUSH_VERSION: Int = 1
    public const val EPSILON: Float = 0.25f
    public const val MAX_CALLIGRAPHY_PRESSURE: Int = 5

    /**
     * A pen's mesh tolerance: a sixteenth of its [size], from a sixteenth of the thinnest pen
     * ([PenPreset.MIN_THICKNESS]) up to [EPSILON] (Android e7a8ddf). The width alone, never the zoom
     * or the screen: the value is stored on the row and replayed everywhere. Highlighters keep
     * [EPSILON].
     */
    public fun penEpsilon(size: Float): Float = (size / 16f).coerceIn(PenPreset.MIN_THICKNESS / 16f, EPSILON)
    /** The highest stored stabilization level. It is not the strongest — see [STABILIZATION_STEPS]. */
    public const val MAX_STABILIZATION: Int = 6

    /**
     * Stored stabilization levels in the order a picker offers them, lightest first.
     *
     * Level 6 (a 5 ms window) is lighter than level 1 (20 ms) but was added after levels 1–5 had
     * been stored on strokes. A level's meaning cannot change, so it took the next free number.
     * Pickers show a position in this list and store the level.
     */
    public val STABILIZATION_STEPS: List<Int> = listOf(0, 6, 1, 2, 3, 4, 5)
    private const val CALLIGRAPHY_PREFIX = "calligraphy-v1-p"

    public fun calligraphy(pressure: Int): String = CALLIGRAPHY_PREFIX + pressure.coerceIn(0, 5)

    public fun penFamilyId(solidLine: Boolean, fountain: Boolean, pressure: Int): String = when {
        !solidLine -> DASHED_LINE
        fountain -> MARKER
        else -> calligraphy(pressure)
    }

    /**
     * Zero means passthrough; positive values are sliding windows at 180 Hz. Levels 1–5 are 20, 40,
     * 60, 90 and 120 ms, and level 6 is 5 ms. ByteInk 0.2.1 and older clamp level 6 to 5, so they
     * draw it at 120 ms.
     */
    public fun windowMillis(stabilization: Int): Int = when (stabilization.coerceIn(0, MAX_STABILIZATION)) {
        0 -> 0; 6 -> 5; 1 -> 20; 2 -> 40; 3 -> 60; 4 -> 90; else -> 120
    }

    public fun describe(familyId: String, stabilization: Int): InkFamilyDefinition {
        val pressure = if (familyId.startsWith(CALLIGRAPHY_PREFIX))
            familyId.removePrefix(CALLIGRAPHY_PREFIX).toIntOrNull()?.coerceIn(0, 5) ?: 3 else 0
        val kind = when {
            familyId == MARKER -> 0
            familyId == HIGHLIGHTER -> 2
            familyId == DASHED_LINE -> 3
            familyId.startsWith(CALLIGRAPHY_PREFIX) -> 4
            else -> 1 // The Android fallback for unknown IDs.
        }
        val response = pressure.toFloat() / 5
        return InkFamilyDefinition(kind, pressure, if (kind == 2) -1 else windowMillis(stabilization),
            1f + (0.45f - 1f) * response, 1f + (1.6f - 1f) * response)
    }
}

/** A highlighter's window is -1: keep its stock input model regardless of stored stabilization. */
public data class InkFamilyDefinition(
    public val kind: Int,
    public val pressureLevel: Int,
    public val windowMillis: Int,
    public val minSize: Float,
    public val maxSize: Float,
)
