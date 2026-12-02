package vn.hamhoc.common.web;

import java.util.regex.Pattern;

public record AppVersion(int major, int minor, int patch)
        implements Comparable<AppVersion> {

    private static final Pattern FORMAT = Pattern.compile(
            "([0-9]+)\\.([0-9]+)\\.([0-9]+)(?:\\+[0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*)?"
    );

    public static AppVersion parse(String value) {
        if (value == null) {
            throw new IllegalArgumentException("App version is required");
        }

        var matcher = FORMAT.matcher(value);
        if (!matcher.matches()) {
            throw new IllegalArgumentException("App version must use major.minor.patch");
        }

        return new AppVersion(
                Integer.parseInt(matcher.group(1)),
                Integer.parseInt(matcher.group(2)),
                Integer.parseInt(matcher.group(3))
        );
    }

    @Override
    public int compareTo(AppVersion other) {
        int majorOrder = Integer.compare(major, other.major);
        if (majorOrder != 0) {
            return majorOrder;
        }

        int minorOrder = Integer.compare(minor, other.minor);
        if (minorOrder != 0) {
            return minorOrder;
        }

        return Integer.compare(patch, other.patch);
    }
}