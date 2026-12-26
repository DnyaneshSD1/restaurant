package com.platform.common.events;

import java.util.List;

/** Lets tests outside this package see the declared topics. */
public final class TopicsAccess {
    private TopicsAccess() {}

    public static List<String> names() {
        return Topics.NAMES;
    }
}
