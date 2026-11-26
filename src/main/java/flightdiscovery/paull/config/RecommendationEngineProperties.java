package flightdiscovery.paull.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Parametros de negocio del motor de recomendacion, configurables con el prefijo
 * {@code flight-discovery.engine} (ver application.properties).
 *
 * <p>Todos los servicios que antes repetian estas constantes las leen de aqui, de modo
 * que solo existe un valor por parametro.</p>
 *
 * @param maxOverrunRatio      proporcion maxima de la duracion estimada sobre el tiempo util
 *                             (1.25 = se admiten candidatas hasta un 25 % por encima, con aviso)
 * @param targetDurationRatio  proporcion del tiempo util que se considera duracion objetivo
 * @param maxRecommendations   numero maximo de rutas devueltas
 * @param interIslandPenalty   puntos restados a rutas interinsulares no solicitadas
 * @param maxCostForScore      coste en euros con el que costScore llega a 0
 * @param weights              pesos de cada componente del totalScore (deben sumar 1)
 * @param daylightLandingMarginMinutes minutos de margen antes del fin del crepusculo civil
 *                             para la hora maxima orientativa de aterrizaje
 */
@ConfigurationProperties(prefix = "flight-discovery.engine")
public record RecommendationEngineProperties(
        @DefaultValue("1.25") double maxOverrunRatio,
        @DefaultValue("0.85") double targetDurationRatio,
        @DefaultValue("5") int maxRecommendations,
        @DefaultValue("35") double interIslandPenalty,
        @DefaultValue("250") double maxCostForScore,
        @DefaultValue Weights weights,
        @DefaultValue("15") int daylightLandingMarginMinutes
) {

    private static final double WEIGHT_SUM_TOLERANCE = 0.001;

    public RecommendationEngineProperties {
        if (maxOverrunRatio < 1.0) {
            throw new IllegalArgumentException("flight-discovery.engine.max-overrun-ratio must be >= 1.0");
        }
        if (targetDurationRatio <= 0.0 || targetDurationRatio > 1.0) {
            throw new IllegalArgumentException("flight-discovery.engine.target-duration-ratio must be in (0, 1]");
        }
        if (maxRecommendations < 1) {
            throw new IllegalArgumentException("flight-discovery.engine.max-recommendations must be >= 1");
        }
        if (maxCostForScore <= 0.0) {
            throw new IllegalArgumentException("flight-discovery.engine.max-cost-for-score must be > 0");
        }
        if (daylightLandingMarginMinutes < 0) {
            throw new IllegalArgumentException("flight-discovery.engine.daylight-landing-margin-minutes must be >= 0");
        }
        if (weights == null) {
            weights = Weights.defaults();
        }
        if (Math.abs(weights.sum() - 1.0) > WEIGHT_SUM_TOLERANCE) {
            throw new IllegalArgumentException(
                    "flight-discovery.engine.weights must sum to 1.0 but sum to " + weights.sum());
        }
    }

    /** Valores por defecto, identicos a los de application.properties. Util en tests. */
    public static RecommendationEngineProperties defaults() {
        return new RecommendationEngineProperties(1.25, 0.85, 5, 35.0, 250.0, Weights.defaults(), 15);
    }

    public record Weights(
            @DefaultValue("0.30") double timeFit,
            @DefaultValue("0.23") double weather,
            @DefaultValue("0.22") double scenic,
            @DefaultValue("0.12") double visualOrientation,
            @DefaultValue("0.08") double preference,
            @DefaultValue("0.05") double cost
    ) {

        public static Weights defaults() {
            return new Weights(0.30, 0.23, 0.22, 0.12, 0.08, 0.05);
        }

        public double sum() {
            return timeFit + weather + scenic + visualOrientation + preference + cost;
        }
    }
}
