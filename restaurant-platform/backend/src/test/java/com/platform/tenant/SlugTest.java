package com.platform.tenant;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class SlugTest {
    @ParameterizedTest
    @CsvSource({"Spice House,spice-house", "  Café Crème!! ,cafe-creme", "Ravi & Sons’ Dhaba,ravi-and-sons-dhaba", "मसाला घर,restaurant", "24x7 Biryani,24x7-biryani"})
    void namesBecomeWebAddresses(String name, String slug) {
        assertThat(Tenants.slug(name)).isEqualTo(slug);
    }
}
