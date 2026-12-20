package com.shoppi.model.preset

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Pure-JVM contract for the one-time preset-seeding marker shared by
 * :core:data (CompanyPresetRepository / OnboardingRepository) and
 * :core:database (migration 9 -> 10). The marker lives in app_settings
 * under `presets_seeded:<companyId>` with value "1".
 */
class PresetSeedMarkerTest {

    @Test
    fun keyIsPrefixedByCompanyId() {
        assertThat(presetSeedMarkerKey("company-1")).isEqualTo("presets_seeded:company-1")
    }

    @Test
    fun distinctCompaniesGetDistinctKeys() {
        assertThat(presetSeedMarkerKey("a")).isNotEqualTo(presetSeedMarkerKey("b"))
    }

    @Test
    fun emptyCompanyIdStillHasThePrefix() {
        assertThat(presetSeedMarkerKey("")).isEqualTo("presets_seeded:")
    }

    @Test
    fun markerValueAndPrefixAreStable() {
        assertThat(PRESET_SEED_MARKER_PREFIX).isEqualTo("presets_seeded:")
        assertThat(PRESET_SEED_MARKER_VALUE).isEqualTo("1")
    }
}
