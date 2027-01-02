package com.vkplatform.iam.platform.web;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class VisitorAddressTest {
    @ParameterizedTest
    @CsvSource({
            "203.0.113.7, 203.0.113.7",
            "' 203.0.113.7 ', 203.0.113.7",
            "::ffff:203.0.113.7, 203.0.113.7",
            "2001:db8:1:2:3:4:5:6, 2001:db8:1:2:0:0:0:0",
            "2001:db8:1:2::9, 2001:db8:1:2:0:0:0:0",
            "2001:db8:1:3::9, 2001:db8:1:3:0:0:0:0"
    })
    void normalizesAddressesSoOneVisitorHasOneForm(String value, String expected) {
        assertThat(VisitorAddress.parse(value)).contains(expected);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "localhost", "example.com", "203.0.113.7:80", "203.0.113.7, 10.0.0.1"})
    void readsOnlyAddressLiterals(String value) {
        assertThat(VisitorAddress.parse(value)).isEmpty();
    }

    @Test
    void usesTheVouchedAddressAndOtherwiseTheCallersOwn() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("2001:db8:1:2::9");
        assertThat(VisitorAddress.of(request)).isEqualTo("2001:db8:1:2:0:0:0:0");

        VisitorAddress.vouch(request, Optional.of("203.0.113.7"));
        assertThat(VisitorAddress.of(request)).isEqualTo("203.0.113.7");

        VisitorAddress.vouch(request, Optional.empty());
        assertThat(VisitorAddress.of(request)).isNull();
    }
}
