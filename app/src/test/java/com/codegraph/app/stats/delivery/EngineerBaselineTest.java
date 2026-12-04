package com.codegraph.app.stats.delivery;

import com.codegraph.core.stats.delivery.*;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EngineerBaselineTest {

    @Test
    void comparesAPeriodTotalAgainstTheBaseline() {
        EngineerComparison c = EngineerBaseline.compare(339, 8.6, 2.0, "test source");
        assertThat(c.periodValue()).isEqualTo(339);
        assertThat(c.baselinePerWeek()).isEqualTo(8.6);
        assertThat(c.periodWeeks()).isEqualTo(2.0);
        assertThat(c.baselineForPeriod()).isEqualTo(17.2);
        assertThat(c.equivalentEngineers()).isEqualTo(339 / 17.2);
        assertThat(c.source()).isEqualTo("test source");
    }

    @Test
    void rejectsNonPositivePeriodWeeksOrBaseline() {
        assertThatThrownBy(() -> EngineerBaseline.compare(10, 2.0, 0, "s")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> EngineerBaseline.compare(10, 2.0, -1, "s")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> EngineerBaseline.compare(10, 0, 2.0, "s")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> EngineerBaseline.compare(10, -2.0, 2.0, "s")).isInstanceOf(IllegalArgumentException.class);
    }
}
