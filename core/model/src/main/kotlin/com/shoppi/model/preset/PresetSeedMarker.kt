package com.shoppi.model.preset

/**
 * One-time preset-seeding marker contract shared by :core:data and
 * :core:database.
 *
 * The marker is one row per company in `app_settings`:
 * `presets_seeded:<companyId>` -> "1". It is the single source of truth
 * for "defaults have already been seeded", replacing the old row-count
 * check that re-seeded defaults after an admin disabled every preset.
 * [PRESET_SEED_MARKER_PREFIX] is also interpolated into migration
 * 9 -> 10's SQL so the two sides cannot drift.
 */
const val PRESET_SEED_MARKER_PREFIX = "presets_seeded:"
const val PRESET_SEED_MARKER_VALUE = "1"

fun presetSeedMarkerKey(companyId: String): String = PRESET_SEED_MARKER_PREFIX + companyId
