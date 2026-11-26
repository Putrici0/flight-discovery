package flightdiscovery.paull.domain.geo;

/**
 * Islas Canarias con una caja geografica aproximada (latitud/longitud).
 *
 * <p>Sirve para saber si un punto esta en la misma isla que el aeropuerto de salida,
 * en vez de fiarse de una etiqueta fija "inter-island" en cada waypoint (que hacia que,
 * por ejemplo, el Teide se tratara como "otra isla" incluso saliendo de Tenerife).
 * Las cajas son orientativas y solo se usan para clasificar puntos, no para navegar.</p>
 */
public enum CanaryIsland {

    GRAN_CANARIA("Gran Canaria", 27.70, 28.20, -15.90, -15.33),
    TENERIFE("Tenerife", 27.98, 28.60, -16.95, -16.10),
    FUERTEVENTURA("Fuerteventura", 28.00, 28.78, -14.55, -13.80),
    LANZAROTE("Lanzarote", 28.83, 29.30, -13.90, -13.40),
    LA_PALMA("La Palma", 28.45, 28.86, -18.01, -17.71),
    LA_GOMERA("La Gomera", 28.00, 28.22, -17.35, -17.09),
    EL_HIERRO("El Hierro", 27.62, 27.86, -18.17, -17.87),
    /** Mar abierto, canales entre islas o fuera de las cajas conocidas. */
    OPEN_SEA("Mar abierto", 0, 0, 0, 0);

    private final String displayName;
    private final double minLatitude;
    private final double maxLatitude;
    private final double minLongitude;
    private final double maxLongitude;

    CanaryIsland(String displayName, double minLatitude, double maxLatitude, double minLongitude, double maxLongitude) {
        this.displayName = displayName;
        this.minLatitude = minLatitude;
        this.maxLatitude = maxLatitude;
        this.minLongitude = minLongitude;
        this.maxLongitude = maxLongitude;
    }

    public String displayName() {
        return displayName;
    }

    public static CanaryIsland of(double latitude, double longitude) {
        for (CanaryIsland island : values()) {
            if (island != OPEN_SEA
                    && latitude >= island.minLatitude && latitude <= island.maxLatitude
                    && longitude >= island.minLongitude && longitude <= island.maxLongitude) {
                return island;
            }
        }
        return OPEN_SEA;
    }
}
