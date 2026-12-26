package com.xenoamess.cyan_potion.laevateinn.story;

import java.util.ArrayList;
import java.util.List;

/** Two path slips on a four-leaf star. With replacement the two draws are ordered. */
public record PathSlips(String first, String second) {
    private static final List<String> PATHS = List.of("AB", "AC", "AD", "BC", "BD", "CD");
    private static final List<PathSlips> PAIRS = enumerate(false);
    private static final List<PathSlips> DRAWS = enumerate(true);

    private static List<PathSlips> enumerate(boolean replace) {
        var result = new ArrayList<PathSlips>();
        for (int i = 0; i < PATHS.size(); i++) {
            for (int j = replace ? 0 : i + 1; j < PATHS.size(); j++) {
                result.add(new PathSlips(PATHS.get(i), PATHS.get(j)));
            }
        }
        return List.copyOf(result);
    }

    public static List<PathSlips> outcomes(boolean replace) {
        return replace ? DRAWS : PAIRS;
    }

    public int sharedEdges() {
        return (int) first.chars().filter(leaf -> second.indexOf(leaf) >= 0).count();
    }
}
