package vn.hamhoc.common.web;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AppVersionTest {

    @Test
    void comparesEachComponentAsANumber() {
        assertThat(AppVersion.parse("2.0.0"))
                .isGreaterThan(AppVersion.parse("1.99.99"));
        assertThat(AppVersion.parse("1.10.0"))
                .isGreaterThan(AppVersion.parse("1.9.3"));
        assertThat(AppVersion.parse("1.9.2"))
                .isLessThan(AppVersion.parse("1.9.3"));
    }

    @Test
    void ignoresBuildMetadata() {
        assertThat(AppVersion.parse("1.2.3+42"))
                .isEqualTo(AppVersion.parse("1.2.3"));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"1.2", "1.x.3", "1.2.3+", "-1.2.3", "2147483648.0.0"})
    void rejectsInvalidVersions(String value) {
        assertThatThrownBy(() -> AppVersion.parse(value))
                .isInstanceOf(IllegalArgumentException.class);
    }
}