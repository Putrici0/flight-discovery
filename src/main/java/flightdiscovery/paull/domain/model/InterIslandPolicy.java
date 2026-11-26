package flightdiscovery.paull.domain.model;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Reglas comunes sobre rutas interinsulares. Antes estaban copiadas en cinco clases.
 *
 * <p>Una ruta es interinsular si lleva la etiqueta {@link #INTER_ISLAND_TAG}. El generador
 * pone esa etiqueta solo cuando la ruta sale realmente de la isla del aeropuerto, y quita
 * las etiquetas heredadas de los waypoints que lo indicaban de forma fija.</p>
 */
public final class InterIslandPolicy {

    public static final String INTER_ISLAND_TAG = "inter-island";
    private static final Set<String> INTER_ISLAND_TAGS = Set.of("inter-island", "islands", "cross-country");
    private static final Set<String> INTER_ISLAND_PREFERENCES = Set.of("inter-island", "islands", "cross-country", "adventure");

    private InterIslandPolicy() {
    }

    public static boolean isInterIslandRoute(FlightRoute route) {
        return route.tags().stream()
                .anyMatch(tag -> tag.equalsIgnoreCase(INTER_ISLAND_TAG) || tag.equalsIgnoreCase("islands"));
    }

    public static boolean isInterIslandPreference(String preference) {
        return preference != null && INTER_ISLAND_PREFERENCES.contains(preference.trim().toLowerCase(Locale.ROOT));
    }

    /** Etiquetas de paisaje sin las marcas interinsulares (que decide el generador). */
    public static List<String> withoutInterIslandTags(List<String> tags) {
        return tags.stream()
                .filter(tag -> !INTER_ISLAND_TAGS.contains(tag.toLowerCase(Locale.ROOT)))
                .toList();
    }
}
