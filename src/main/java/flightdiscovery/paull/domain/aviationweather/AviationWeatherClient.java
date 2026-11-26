package flightdiscovery.paull.domain.aviationweather;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import flightdiscovery.paull.domain.model.AviationCloudLayer;
import flightdiscovery.paull.domain.model.MetarReport;
import flightdiscovery.paull.domain.model.TafForecastPeriod;
import flightdiscovery.paull.domain.model.TafReport;

@Service
public class AviationWeatherClient {

    private static final Logger LOGGER = LoggerFactory.getLogger(AviationWeatherClient.class);

    public static final String PROVIDER = "AviationWeather.gov";
    public static final String BASE_URL = "https://aviationweather.gov";
    private static final Duration METAR_TTL = Duration.ofMinutes(5);
    private static final Duration TAF_TTL = Duration.ofMinutes(10);
    private static final String USER_AGENT = "FlightDiscovery/0.0.1";
    /** Tras un fallo, no se reintenta el mismo aeropuerto durante este tiempo. */
    private static final Duration FAILURE_TTL = Duration.ofMinutes(1);
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(3);
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(5);
    private static final ObjectMapper JSON = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private final RestClient restClient;
    private final Clock clock;
    private final Map<String, CacheEntry<Optional<MetarReport>>> metarCache = new ConcurrentHashMap<>();
    private final Map<String, CacheEntry<Optional<TafReport>>> tafCache = new ConcurrentHashMap<>();

    public AviationWeatherClient() {
        this(RestClient.builder()
                .baseUrl(BASE_URL)
                .defaultHeader("User-Agent", USER_AGENT)
                .requestFactory(requestFactoryWithTimeouts())
                .build(), Clock.systemUTC());
    }

    private static SimpleClientHttpRequestFactory requestFactoryWithTimeouts() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(CONNECT_TIMEOUT);
        factory.setReadTimeout(READ_TIMEOUT);
        return factory;
    }

    AviationWeatherClient(RestClient restClient, Clock clock) {
        this.restClient = restClient;
        this.clock = clock;
    }

    public Optional<MetarReport> latestMetar(String airportCode) {
        String normalizedCode = normalizeAirportCode(airportCode);
        return cached("metar:" + normalizedCode, METAR_TTL, metarCache, () -> fetchMetar(normalizedCode));
    }

    public Optional<TafReport> latestTaf(String airportCode) {
        String normalizedCode = normalizeAirportCode(airportCode);
        return cached("taf:" + normalizedCode, TAF_TTL, tafCache, () -> fetchTaf(normalizedCode));
    }

    private Optional<MetarReport> fetchMetar(String airportCode) {
        try {
            JsonNode body = restClient.get()
                    .uri(uriBuilder -> uriBuilder
                            .path("/api/data/metar")
                            .queryParam("ids", airportCode)
                            .queryParam("format", "json")
                            .build())
                    .retrieve()
                    .onStatus(status -> status.value() == 204, (request, clientResponse) -> {
                    })
                    .body(JsonNode.class);

            return firstReport(body, MetarApiReport.class).map(this::toMetarReport);
        } catch (RestClientException | IllegalArgumentException exception) {
            throw new AviationWeatherException("Unable to retrieve METAR from AviationWeather.gov", exception);
        }
    }

    private Optional<TafReport> fetchTaf(String airportCode) {
        try {
            JsonNode body = restClient.get()
                    .uri(uriBuilder -> uriBuilder
                            .path("/api/data/taf")
                            .queryParam("ids", airportCode)
                            .queryParam("format", "json")
                            .build())
                    .retrieve()
                    .onStatus(HttpStatusCode::isError, (request, clientResponse) -> {
                        if (clientResponse.getStatusCode().value() != 204) {
                            throw new AviationWeatherException("AviationWeather.gov TAF request failed", null);
                        }
                    })
                    .body(JsonNode.class);

            return firstReport(body, TafApiReport.class).map(this::toTafReport);
        } catch (RestClientException | IllegalArgumentException exception) {
            throw new AviationWeatherException("Unable to retrieve TAF from AviationWeather.gov", exception);
        }
    }

    /**
     * La API real devuelve una lista JSON ([{...}]); se acepta tambien el formato
     * {"value": [...]} por compatibilidad. Devuelve el primer informe, si existe.
     */
    private <R> Optional<R> firstReport(JsonNode body, Class<R> type) {
        if (body == null || body.isNull() || body.isMissingNode()) {
            return Optional.empty();
        }
        JsonNode reports = body.isArray() ? body : body.path("value");
        if (!reports.isArray() || reports.isEmpty()) {
            return Optional.empty();
        }
        try {
            return Optional.of(JSON.treeToValue(reports.get(0), type));
        } catch (com.fasterxml.jackson.core.JsonProcessingException exception) {
            throw new IllegalArgumentException("Unexpected AviationWeather.gov report format", exception);
        }
    }

    /**
     * Cache por aeropuerto. Los fallos tambien se recuerdan durante FAILURE_TTL para no
     * repetir la misma llamada lenta o fallida en cada una de las rutas evaluadas.
     */
    private <T> T cached(String key, Duration ttl, Map<String, CacheEntry<T>> cache, CacheLoader<T> loader) {
        CacheEntry<T> cachedEntry = cache.get(key);
        Instant now = clock.instant();
        if (cachedEntry != null && cachedEntry.expiresAt().isAfter(now)) {
            if (cachedEntry.failure() != null) {
                throw cachedEntry.failure();
            }
            return cachedEntry.value();
        }

        try {
            T value = loader.load();
            cache.put(key, new CacheEntry<>(value, null, now.plus(ttl)));
            return value;
        } catch (AviationWeatherException exception) {
            LOGGER.warn("AviationWeather.gov lookup {} failed; not retried for {}: {}", key, FAILURE_TTL, rootMessage(exception));
            cache.put(key, new CacheEntry<>(null, exception, now.plus(FAILURE_TTL)));
            throw exception;
        }
    }

    private MetarReport toMetarReport(MetarApiReport report) {
        Instant observedAt = epochSeconds(report.obsTime());
        Instant receivedAt = parseInstant(report.receiptTime());

        return new MetarReport(
                report.icaoId(),
                report.name(),
                report.rawOb(),
                toIsoString(observedAt),
                toIsoString(receivedAt),
                ageMinutes(observedAt),
                report.fltCat(),
                report.wdir(),
                report.wspd(),
                report.wgst(),
                report.visib(),
                report.altim(),
                report.temp(),
                report.dewp(),
                report.wxString(),
                toCloudLayers(report.clouds()),
                PROVIDER
        );
    }

    private TafReport toTafReport(TafApiReport report) {
        Instant issuedAt = parseInstant(report.issueTime());

        return new TafReport(
                report.icaoId(),
                report.name(),
                report.rawTAF(),
                toIsoString(issuedAt),
                toIsoString(parseInstant(report.bulletinTime())),
                toIsoString(epochSeconds(report.validTimeFrom())),
                toIsoString(epochSeconds(report.validTimeTo())),
                ageMinutes(issuedAt),
                report.fcsts() == null
                        ? List.of()
                        : report.fcsts().stream().map(this::toForecastPeriod).toList(),
                PROVIDER
        );
    }

    private TafForecastPeriod toForecastPeriod(TafApiForecast forecast) {
        return new TafForecastPeriod(
                toIsoString(epochSeconds(forecast.timeFrom())),
                toIsoString(epochSeconds(forecast.timeTo())),
                toIsoString(epochSeconds(forecast.timeBec())),
                forecast.fcstChange(),
                forecast.probability(),
                forecast.wdir(),
                forecast.wspd(),
                forecast.wgst(),
                forecast.visib(),
                forecast.wxString(),
                toCloudLayers(forecast.clouds())
        );
    }

    private List<AviationCloudLayer> toCloudLayers(List<ApiCloudLayer> clouds) {
        if (clouds == null) {
            return List.of();
        }

        return clouds.stream()
                .map(cloud -> new AviationCloudLayer(cloud.cover(), cloud.base(), cloud.type()))
                .toList();
    }

    private Long ageMinutes(Instant issuedAt) {
        if (issuedAt == null) {
            return null;
        }

        return Math.max(0L, Duration.between(issuedAt, clock.instant()).toMinutes());
    }

    private Instant epochSeconds(Long epochSeconds) {
        return epochSeconds == null ? null : Instant.ofEpochSecond(epochSeconds);
    }

    private Instant parseInstant(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }

        return Instant.parse(value);
    }

    private String toIsoString(Instant instant) {
        return instant == null ? null : instant.toString();
    }

    private String normalizeAirportCode(String airportCode) {
        if (airportCode == null || airportCode.isBlank()) {
            throw new IllegalArgumentException("airportCode is required");
        }

        return airportCode.trim().toUpperCase();
    }

    private static String rootMessage(Throwable throwable) {
        Throwable root = throwable;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        return root.getClass().getSimpleName() + ": " + root.getMessage();
    }

    private interface CacheLoader<T> {
        T load();
    }

    private record CacheEntry<T>(
            T value,
            AviationWeatherException failure,
            Instant expiresAt
    ) {
    }



    private record MetarApiReport(
            String icaoId,
            String receiptTime,
            Long obsTime,
            Integer temp,
            Integer dewp,
            Object wdir,
            Integer wspd,
            Integer wgst,
            String visib,
            Integer altim,
            String rawOb,
            String name,
            String fltCat,
            String wxString,
            List<ApiCloudLayer> clouds
    ) {
    }

    private record TafApiReport(
            String icaoId,
            String bulletinTime,
            String issueTime,
            Long validTimeFrom,
            Long validTimeTo,
            String rawTAF,
            String name,
            List<TafApiForecast> fcsts
    ) {
    }

    private record TafApiForecast(
            Long timeFrom,
            Long timeTo,
            Long timeBec,
            String fcstChange,
            Integer probability,
            Object wdir,
            Integer wspd,
            Integer wgst,
            String visib,
            String wxString,
            List<ApiCloudLayer> clouds
    ) {
    }

    private record ApiCloudLayer(
            String cover,
            Integer base,
            String type
    ) {
    }
}
