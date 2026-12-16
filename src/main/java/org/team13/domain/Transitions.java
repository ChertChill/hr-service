package org.team13.domain;

import java.util.Map;

public final class Transitions {
    private static final Map<String, String> REQUIRED =
            Map.of(
                    "accept",
                    "proposed",
                    "reject",
                    "proposed",
                    "confirm-offer",
                    "accepted",
                    "start",
                    "offer_confirmed");
    private static final Map<String, String> TARGET =
            Map.of(
                    "accept",
                    "accepted",
                    "reject",
                    "rejected",
                    "confirm-offer",
                    "offer_confirmed",
                    "start",
                    "started");

    private Transitions() {}

    public static boolean allowed(String action, String current) {
        return REQUIRED.containsKey(action) && REQUIRED.get(action).equals(current);
    }

    public static String required(String action) {
        return REQUIRED.get(action);
    }

    public static String target(String action) {
        return TARGET.get(action);
    }
}
