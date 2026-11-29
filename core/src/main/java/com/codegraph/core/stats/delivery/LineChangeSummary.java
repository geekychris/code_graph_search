package com.codegraph.core.stats.delivery;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * Lines changed, both as git reports them ({@code raw}) and with generated and
 * vendored files excluded ({@code filtered}), per {@link GeneratedFileFilter}.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record LineChangeSummary(LineCounts raw, LineCounts filtered) {

    public static final LineChangeSummary ZERO = new LineChangeSummary(LineCounts.ZERO, LineCounts.ZERO);

    public LineChangeSummary add(LineChangeSummary other) {
        return new LineChangeSummary(raw.add(other.raw), filtered.add(other.filtered));
    }
}
