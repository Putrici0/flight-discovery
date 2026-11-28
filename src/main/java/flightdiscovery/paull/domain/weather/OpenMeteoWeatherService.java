package flightdiscovery.paull.domain.weather;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import flightdiscovery.paull.domain.model.FlightRoute;
import flightdiscovery.paull.domain.model.WeatherData;
import flightdiscovery.paull.domain.model.Waypoint;

@Service
@ConditionalOnProperty(name = "weather.provider", havingValue = "open-meteo")
public class OpenMeteoWeatherService implements WeatherService {

    private static final String BASE_URL = "https://api.open-meteo.com";
    private static final String HOURLY_VARIABLES = String.join(",",
            "temperature_2m",
            "wind_speed_10m",
            "cloud_cover",
            "precipitation_probability",
            "visibility"
    );
    private static final double DEFAULT_VISIBILITY_METERS = 10000.0;
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(3);
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(5);
    /** Tras un fallo en una celda/dia, no se vuelve a consultar durante este tiempo. */
    private static final Duration FAILURE_TTL = Duration.ofMinutes(1);
    /** Open-Meteo actualiza sus modelos cada hora; una prevision cacheada caduca antes. */
    private static final Duration FORECAST_TTL = Duration.ofMinutes(30);
    /** Limite de entradas en cache; al superarlo se vacia (evita crecimiento ilimitado). */
    private static final int MAX_CACHE_ENTRIES = 2_000;
    /** Peticiones simultaneas a Open-Meteo al precargar una busqueda. */
    private static final int PREFETCH_PARALLELISM = 6;

    private final RestClient restClient;
    private final WeatherService fallbackWeatherService;
    /**
     * Prevision horaria de un dia completo por celda de 0.1 grados (unos 10 km). Una sola peticion
     * sirve para todas las horas de ese dia, asi que consultar cada punto de la ruta a su hora de paso
     * no multiplica las llamadas.
     */
    private final Map<String, CachedForecast> cache = new ConcurrentHashMap<>();
    private final Map<String, Instant> failedUntil = new ConcurrentHashMap<>();
    private final Clock clock;

    public OpenMeteoWeatherService() {
        this(RestClient.builder()
                .baseUrl(BASE_URL)
                .requestFactory(requestFactoryWithTimeouts())
                .build(), new MockWeatherService());
    }

    OpenMeteoWeatherService(RestClient restClient, WeatherService fallbackWeatherService) {
        this(restClient, fallbackWeatherService, Clock.systemUTC());
    }

    OpenMeteoWeatherService(RestClient restClient, WeatherService fallbackWeatherService, Clock clock) {
        this.restClient = restClient;
        this.fallbackWeatherService = fallbackWeatherService;
        this.clock = clock;
    }

    private static SimpleClientHttpRequestFactory requestFactoryWithTimeouts() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(CONNECT_TIMEOUT);
        factory.setReadTimeout(READ_TIMEOUT);
        return factory;
    }

    @Override
    public WeatherData weatherFor(FlightRoute route) {
        return weatherFor(route, LocalDateTime.now().withSecond(0).withNano(0));
    }

    @Override
    public WeatherData weatherFor(FlightRoute route, LocalDateTime plannedDepartureDateTime) {
        try {
            return weatherFor(
                    route.departureAirport().latitude(),
                    route.departureAirport().longitude(),
                    plannedDepartureDateTime
            );
        } catch (WeatherServiceException exception) {
            return fallbackWeatherService.weatherFor(route);
        }
    }

    @Override
    public WeatherData weatherFor(
            double latitude,
            double longitude,
            LocalDateTime plannedDepartureDateTime
    ) {
        double cellLatitude = toCell(latitude);
        double cellLongitude = toCell(longitude);
        LocalDate date = plannedDepartureDateTime.toLocalDate();
        String cacheKey = cellLatitude + ":" + cellLongitude + ":" + date;
        Instant now = clock.instant();

        try {
            CachedForecast cached = cache.get(cacheKey);
            if (cached != null && cached.fetchedAt().plus(FORECAST_TTL).isAfter(now)) {
                return toWeatherData(cached.response(), plannedDepartureDateTime);
            }
            Instant retryAfter = failedUntil.get(cacheKey);
            if (retryAfter != null && retryAfter.isAfter(now)) {
                throw new WeatherServiceException("Open-Meteo lookup failed recently; not retried yet");
            }

            OpenMeteoForecastResponse response = fetchForecast(cellLatitude, cellLongitude, date);
            WeatherData weatherData = toWeatherData(response, plannedDepartureDateTime);
            if (cache.size() >= MAX_CACHE_ENTRIES) {
                cache.clear();
            }
            cache.put(cacheKey, new CachedForecast(response, now));
            failedUntil.remove(cacheKey);
            return weatherData;
        } catch (RestClientException | IllegalArgumentException | NullPointerException exception) {
            failedUntil.put(cacheKey, now.plus(FAILURE_TTL));
            throw new WeatherServiceException("Unable to retrieve weather data from Open-Meteo", exception);
        }
    }

    /**
     * Descarga en paralelo las celdas que aun no estan en cache. Una busqueda toca unas 30 celdas;
     * en serie eran varios segundos de espera la primera vez que se consultaba un dia.
     */
    @Override
    public void prefetch(Collection<Waypoint> points, LocalDate date) {
        Map<String, Waypoint> missingCells = new LinkedHashMap<>();
        Instant now = clock.instant();
        for (Waypoint point : points) {
            String key = toCell(point.latitude()) + ":" + toCell(point.longitude()) + ":" + date;
            CachedForecast cached = cache.get(key);
            Instant retryAfter = failedUntil.get(key);
            boolean fresh = cached != null && cached.fetchedAt().plus(FORECAST_TTL).isAfter(now);
            boolean recentlyFailed = retryAfter != null && retryAfter.isAfter(now);
            if (!fresh && !recentlyFailed) {
                missingCells.putIfAbsent(key, point);
            }
        }
        if (missingCells.size() < 2) {
            return;
        }
        LocalDateTime noon = date.atTime(12, 0);
        try (ExecutorService executor = Executors.newFixedThreadPool(Math.min(PREFETCH_PARALLELISM, missingCells.size()))) {
            for (Waypoint point : missingCells.values()) {
                executor.submit(() -> {
                    try {
                        weatherFor(point.latitude(), point.longitude(), noon);
                    } catch (WeatherServiceException ignored) {
                        // El fallo queda en failedUntil y la consulta normal usara el respaldo.
                    }
                });
            }
        }
    }

    private record CachedForecast(OpenMeteoForecastResponse response, Instant fetchedAt) {
    }

    /** Redondea a 0.1 grados: se pide y se cachea la misma celda. */
    private static double toCell(double coordinate) {
        return Math.round(coordinate * 10.0) / 10.0;
    }

    private OpenMeteoForecastResponse fetchForecast(double latitude, double longitude, LocalDate date) {
        return restClient.get()
                .uri(uriBuilder -> uriBuilder
                        .path("/v1/forecast")
                        .queryParam("latitude", latitude)
                        .queryParam("longitude", longitude)
                        .queryParam("hourly", HOURLY_VARIABLES)
                        .queryParam("wind_speed_unit", "kmh")
                        .queryParam("timezone", "auto")
                        .queryParam("start_date", date)
                        .queryParam("end_date", date)
                        .build())
                .retrieve()
                .body(OpenMeteoForecastResponse.class);
    }

    private WeatherData toWeatherData(OpenMeteoForecastResponse response, LocalDateTime plannedDepartureDateTime) {
        OpenMeteoHourly hourly = response.hourly();
        int index = closestHourlyIndex(hourly.time(), plannedDepartureDateTime.truncatedTo(ChronoUnit.HOURS));
        double windKmh = requiredValue(hourly.windSpeed10m(), index, "wind_speed_10m");
        double cloudCoverPercent = requiredValue(hourly.cloudCover(), index, "cloud_cover");
        double precipitationProbability = requiredValue(hourly.precipitationProbability(), index, "precipitation_probability");
        double visibilityKm = optionalValue(hourly.visibility(), index, DEFAULT_VISIBILITY_METERS) / 1000.0;
        double temperatureCelsius = requiredValue(hourly.temperature2m(), index, "temperature_2m");

        return new WeatherData(
                round(windKmh),
                round(cloudCoverPercent),
                round(precipitationProbability),
                round(visibilityKm),
                round(temperatureCelsius),
                round(weatherScore(windKmh, cloudCoverPercent, precipitationProbability, visibilityKm)),
                "open-meteo",
                false
        );
    }

    private int closestHourlyIndex(List<String> times, LocalDateTime plannedDepartureDateTime) {
        if (times == null || times.isEmpty()) {
            throw new IllegalArgumentException("Open-Meteo response does not include hourly time values");
        }

        int closestIndex = 0;
        long closestDistanceMinutes = Long.MAX_VALUE;
        for (int index = 0; index < times.size(); index++) {
            LocalDateTime time = LocalDateTime.parse(times.get(index));
            long distanceMinutes = Math.abs(ChronoUnit.MINUTES.between(time, plannedDepartureDateTime));
            if (distanceMinutes < closestDistanceMinutes) {
                closestIndex = index;
                closestDistanceMinutes = distanceMinutes;
            }
        }

        return closestIndex;
    }

    private double requiredValue(List<Double> values, int index, String fieldName) {
        if (values == null || values.size() <= index || values.get(index) == null) {
            throw new IllegalArgumentException("Open-Meteo response does not include " + fieldName);
        }

        return values.get(index);
    }

    private double optionalValue(List<Double> values, int index, double defaultValue) {
        if (values == null || values.size() <= index || values.get(index) == null) {
            return defaultValue;
        }

        return values.get(index);
    }

    private double weatherScore(
            double windKmh,
            double cloudCoverPercent,
            double precipitationProbability,
            double visibilityKm
    ) {
        double windScore = 100.0 - Math.min(100.0, windKmh / 45.0 * 100.0);
        double cloudScore = cloudCoverPercent <= 55.0
                ? 100.0 - Math.abs(cloudCoverPercent - 30.0) * 0.7
                : 82.5 - (cloudCoverPercent - 55.0) * 1.5;
        double precipitationScore = 100.0 - precipitationProbability * 1.35;
        double visibilityScore = visibilityKm >= 20.0
                ? 100.0
                : Math.max(0.0, visibilityKm / 20.0 * 100.0);

        return clamp(windScore * 0.30
                + cloudScore * 0.20
                + precipitationScore * 0.30
                + visibilityScore * 0.20);
    }

    private double clamp(double value) {
        return Math.max(0.0, Math.min(100.0, value));
    }

    private double round(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private record OpenMeteoForecastResponse(
            OpenMeteoHourly hourly
    ) {
    }

    private record OpenMeteoHourly(
            List<String> time,
            @com.fasterxml.jackson.annotation.JsonProperty("temperature_2m")
            List<Double> temperature2m,
            @com.fasterxml.jackson.annotation.JsonProperty("wind_speed_10m")
            List<Double> windSpeed10m,
            @com.fasterxml.jackson.annotation.JsonProperty("cloud_cover")
            List<Double> cloudCover,
            @com.fasterxml.jackson.annotation.JsonProperty("precipitation_probability")
            List<Double> precipitationProbability,
            List<Double> visibility
    ) {
    }
}
