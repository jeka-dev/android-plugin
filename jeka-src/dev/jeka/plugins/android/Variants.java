package dev.jeka.plugins.android;


import java.util.*;

/**
 * The variant of an app: its product flavors, one per dimension, and its build type.
 */
final class Variants {

    static final String DEFAULT_DIMENSION = "default";

    private Variants() {
    }

    /**
     * A selected variant.
     *
     * @param flavors The flavors, in the order of their dimensions (the first one has the highest priority).
     */
    record Variant(List<String> flavors, List<JkFlavorOptions> flavorOptions, String buildType) {

        /**
         * The name of the variant, as 'freeDebug'.
         */
        String name() {
            StringBuilder sb = new StringBuilder();
            for (String flavor : flavors) {
                sb.append(sb.isEmpty() ? flavor : capitalize(flavor));
            }
            return sb.isEmpty() ? buildType : sb + capitalize(buildType);
        }

        /**
         * The names of the source sets, from the highest priority to the lowest: the variant, the build type, the
         * combination of the flavors (with several dimensions), each flavor, and main.
         */
        List<String> sourceSets() {
            LinkedHashSet<String> result = new LinkedHashSet<>();
            result.add(name());
            result.add(buildType);
            if (flavors.size() > 1) {
                StringBuilder combined = new StringBuilder();
                flavors.forEach(flavor -> combined.append(combined.isEmpty() ? flavor : capitalize(flavor)));
                result.add(combined.toString());
            }
            result.addAll(flavors);
            result.add("main");
            return new ArrayList<>(result);
        }

        /**
         * The value of the first flavor setting it, by dimension order, or null.
         */
        <T> T flavorValue(java.util.function.Function<JkFlavorOptions, T> getter) {
            for (JkFlavorOptions options : flavorOptions) {
                T value = getter.apply(options);
                if (value != null && !(value instanceof String text && text.isBlank())) {
                    return value;
                }
            }
            return null;
        }

        /**
         * The values of all flavors, the last dimension first, so that the first dimension wins when merged in
         * order.
         */
        List<String> flavorValues(java.util.function.Function<JkFlavorOptions, String> getter) {
            List<String> result = new ArrayList<>();
            for (int i = flavorOptions.size() - 1; i >= 0; i--) {
                String value = getter.apply(flavorOptions.get(i));
                if (!(value == null || value.isBlank())) {
                    result.add(value);
                }
            }
            return result;
        }

        /**
         * The suffixes of all flavors, in the order of their dimensions.
         */
        String flavorSuffix(java.util.function.Function<JkFlavorOptions, String> getter) {
            StringBuilder sb = new StringBuilder();
            for (JkFlavorOptions options : flavorOptions) {
                String value = getter.apply(options);
                if (!(value == null || value.isBlank())) {
                    sb.append(value.trim());
                }
            }
            return sb.toString();
        }
    }

    /**
     * Returns the variant made of the selected flavors (comma-separated, one per dimension; the first flavor of
     * each dimension if not selected) and the build type.
     */
    static Variant select(Map<String, JkFlavorOptions> flavors, String dimensions, String selection,
                          String buildType) {
        if (flavors.isEmpty()) {
            if (!(selection == null || selection.isBlank())) {
                throw new IllegalStateException("@android.flavor=" + selection.trim() + " is set, but no flavor is "
                        + "declared: declare them as '@android.flavors.<name>.applicationIdSuffix=...'.");
            }
            return new Variant(List.of(), List.of(), buildType);
        }
        List<String> dimensionList = dimensions(dimensions);
        // Flavors by dimension
        Map<String, List<String>> byDimension = new LinkedHashMap<>();
        dimensionList.forEach(dimension -> byDimension.put(dimension, new ArrayList<>()));
        flavors.forEach((name, options) -> {
            String dimension = (options.dimension == null || options.dimension.isBlank()) ? null : options.dimension.trim();
            if (dimension == null) {
                if (dimensionList.size() > 1) {
                    throw new IllegalStateException("Flavor '" + name + "' has no dimension: set "
                            + "'@android.flavors." + name + ".dimension' to one of " + dimensionList + ".");
                }
                dimension = dimensionList.get(0);
            }
            List<String> names = byDimension.get(dimension);
            if (names == null) {
                throw new IllegalStateException("Flavor '" + name + "' has the dimension '" + dimension
                        + "', which is not in @android.flavorDimensions " + dimensionList + ".");
            }
            names.add(name);
        });
        Set<String> selected = new LinkedHashSet<>();
        if (!(selection == null || selection.isBlank())) {
            for (String name : selection.split(",")) {
                if (!name.isBlank()) {
                    selected.add(name.trim());
                }
            }
        }
        for (String name : selected) {
            if (!flavors.containsKey(name)) {
                throw new IllegalStateException("Unknown flavor '" + name + "' in @android.flavor. Flavors: "
                        + flavors.keySet() + ".");
            }
        }
        List<String> result = new ArrayList<>();
        for (Map.Entry<String, List<String>> entry : byDimension.entrySet()) {
            List<String> names = entry.getValue();
            if (names.isEmpty()) {
                throw new IllegalStateException("Dimension '" + entry.getKey() + "' has no flavor.");
            }
            List<String> chosen = names.stream().filter(selected::contains).toList();
            if (chosen.size() > 1) {
                throw new IllegalStateException("@android.flavor selects several flavors of the dimension '"
                        + entry.getKey() + "': " + chosen + ". Select one per dimension.");
            }
            result.add(chosen.isEmpty() ? names.get(0) : chosen.get(0));
        }
        return new Variant(result, result.stream().map(flavors::get).toList(), buildType);
    }

    /**
     * All the variants, as 'freeDebug', for the specified flavors and build types.
     */
    static List<String> all(Map<String, JkFlavorOptions> flavors, String dimensions, List<String> buildTypes) {
        List<String> result = new ArrayList<>();
        for (List<String> combination : combinations(flavors, dimensions, null)) {
            for (String buildType : buildTypes) {
                result.add(new Variant(combination, List.of(), buildType).name());
            }
        }
        return result;
    }

    /**
     * The combinations of a flavor of each dimension, having all the selected flavors (comma-separated, none for all
     * the combinations). A single empty combination without flavors.
     */
    static List<List<String>> combinations(Map<String, JkFlavorOptions> flavors, String dimensions, String selection) {
        List<List<String>> combinations = new ArrayList<>();
        combinations.add(List.of());
        if (!flavors.isEmpty()) {
            List<String> dimensionList = dimensions(dimensions);
            for (String dimension : dimensionList) {
                List<String> names = flavors.entrySet().stream()
                        .filter(e -> dimension.equals((e.getValue().dimension == null || e.getValue().dimension.isBlank())
                                ? dimensionList.get(0) : e.getValue().dimension.trim()))
                        .map(Map.Entry::getKey)
                        .toList();
                List<List<String>> next = new ArrayList<>();
                for (List<String> combination : combinations) {
                    for (String name : names) {
                        List<String> extended = new ArrayList<>(combination);
                        extended.add(name);
                        next.add(extended);
                    }
                }
                combinations = next;
            }
        }
        List<String> selected = selection == null ? List.of()
                : Arrays.stream(selection.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
        return combinations.stream().filter(combination -> combination.containsAll(selected)).toList();
    }

    private static List<String> dimensions(String dimensions) {
        if ((dimensions == null || dimensions.isBlank())) {
            return List.of(DEFAULT_DIMENSION);
        }
        return Arrays.stream(dimensions.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
    }

    static String capitalize(String text) {
        return text.isEmpty() ? text : Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

}
