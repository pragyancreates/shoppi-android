
package com.shoppi.model.preset

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SlugifyTest {

    @Test fun `basic lowercasing and space collapsing`() {
        assertThat(slugifyCategory("Home Appliances")).isEqualTo("home-appliances")
        assertThat(slugifyCategory("  Electronics   &   Electrical  "))
            .isEqualTo("electronics-and-electrical")
        assertThat(slugifyCategory("TVs & Audio!!")).isEqualTo("tvs-and-audio")
    }

    @Test fun `ampersand becomes and without added spaces`() {
        assertThat(slugifyCategory("Fish&Chips")).isEqualTo("fishandchips")
        assertThat(slugifyCategory("A&B")).isEqualTo("aandb")
    }

    @Test fun `punctuation runs collapse to one hyphen and edges are stripped`() {
        assertThat(slugifyCategory("--Water Purifier / RO--")).isEqualTo("water-purifier-ro")
        assertThat(slugifyCategory("Rice / Atta / Dal")).isEqualTo("rice-atta-dal")
    }

    @Test fun `non ascii letters become hyphens like the web regex`() {
        assertThat(slugifyCategory("Müller")).isEqualTo("m-ller")
        assertThat(slugifyCategory("Café")).isEqualTo("caf")
    }

    @Test fun `result is truncated to 60 chars web slice semantics`() {
        assertThat(slugifyCategory("a".repeat(70))).isEqualTo("a".repeat(60))
        // The web slice runs after hyphen stripping and does not re-strip:
        // 59 letters + hyphen + letter is 61 chars, slice(0, 60) keeps the hyphen.
        assertThat(slugifyCategory("a".repeat(59) + " b")).isEqualTo("a".repeat(59) + "-")
    }

    @Test fun `empty result falls back to category plus base36 clock`() {
        assertThat(slugifyCategory("", nowMillis = 0)).isEqualTo("category-0")
        assertThat(slugifyCategory("---", nowMillis = 35)).isEqualTo("category-z")
        assertThat(slugifyCategory("!!!", nowMillis = 36)).isEqualTo("category-10")
        assertThat(slugifyCategory("   ", nowMillis = 0)).isEqualTo("category-0")
    }
}
