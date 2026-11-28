package flightdiscovery.paull.domain.weather;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.queryParam;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import flightdiscovery.paull.domain.model.Airport;
import flightdiscovery.paull.domain.model.FlightRoute;
import flightdiscovery.paull.domain.model.RouteType;
import flightdiscovery.paull.domain.model.WeatherData;
import flightdiscovery.paull.domain.model.Waypoint;

class OpenMeteoWeatherServiceTest {

    @Test
    void mapsOpenMeteoHourlyForecastToWeatherData() {
        RestClient.Builder restClientBuilder = RestClient.builder().baseUrl("https://api.open-meteo.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(restClientBuilder).build();
        OpenMeteoWeatherService weatherService = new OpenMeteoWeatherService(
                restClientBuilder.build(),
                new MockWeatherService()
        );
        server.expect(requestTo(containsString("/v1/forecast")))
                .andExpect(queryParam("latitude", "28.0"))
                .andExpect(queryParam("longitude", "-15.0"))
                .andExpect(queryParam("start_date", "2026-08-25"))
                .andExpect(queryParam("end_date", "2026-08-25"))
                .andRespond(withSuccess("""
                        {
                          "hourly": {
                            "time": ["2026-08-25T09:00", "2026-08-25T10:00"],
                            "temperature_2m": [22.5, 23.7],
                            "wind_speed_10m": [12.0, 18.5],
                            "cloud_cover": [35.0, 42.0],
                            "precipitation_probability": [5.0, 10.0],
                            "visibility": [24000.0, 18000.0]
                          }
                        }
                        """, MediaType.APPLICATION_JSON));

        WeatherData weatherData = weatherService.weatherFor(
                28.0,
                -15.0,
                LocalDateTime.parse("2026-08-25T10:20")
        );

        assertEquals(18.5, weatherData.windKmh(), 0.01);
        assertEquals(42.0, weatherData.cloudCoverPercent(), 0.01);
        assertEquals(10.0, weatherData.precipitationProbability(), 0.01);
        assertEquals(18.0, weatherData.visibilityKm(), 0.01);
        assertEquals(23.7, weatherData.temperatureCelsius(), 0.01);
        assertTrue(weatherData.weatherScore() >= 0.0);
        assertTrue(weatherData.weatherScore() <= 100.0);
        server.verify();
    }

    @Test
    void explicitCoordinateLookupThrowsControlledErrorWhenOpenMeteoFails() {
        RestClient.Builder restClientBuilder = RestClient.builder().baseUrl("https://api.open-meteo.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(restClientBuilder).build();
        OpenMeteoWeatherService weatherService = new OpenMeteoWeatherService(
                restClientBuilder.build(),
                new MockWeatherService()
        );
        server.expect(requestTo(containsString("/v1/forecast")))
                .andRespond(withServerError());

        assertThrows(WeatherServiceException.class, () -> weatherService.weatherFor(
                28.0,
                -15.0,
                LocalDateTime.parse("2026-08-25T10:00")
        ));
        server.verify();
    }

    @Test
    void routeLookupFallsBackToMockWeatherWhenOpenMeteoFails() {
        RestClient.Builder restClientBuilder = RestClient.builder().baseUrl("https://api.open-meteo.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(restClientBuilder).build();
        OpenMeteoWeatherService weatherService = new OpenMeteoWeatherService(
                restClientBuilder.build(),
                new MockWeatherService()
        );
        FlightRoute route = route();
        server.expect(requestTo(containsString("/v1/forecast")))
                .andRespond(withServerError());

        WeatherData fallbackWeatherData = weatherService.weatherFor(route, LocalDateTime.parse("2026-08-25T10:00"));

        assertEquals(new MockWeatherService().weatherFor(route), fallbackWeatherData);
        server.verify();
    }

    @Test
    void failedLookupIsNotRetriedImmediately() {
        RestClient.Builder restClientBuilder = RestClient.builder().baseUrl("https://api.open-meteo.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(restClientBuilder).build();
        OpenMeteoWeatherService weatherService = new OpenMeteoWeatherService(
                restClientBuilder.build(),
                new MockWeatherService()
        );
        // Solo se espera una peticion: la segunda consulta del mismo punto/hora usa la cache de fallos.
        server.expect(requestTo(containsString("/v1/forecast")))
                .andRespond(withServerError());
        LocalDateTime departure = LocalDateTime.parse("2026-08-25T10:00");

        org.junit.jupiter.api.Assertions.assertThrows(WeatherServiceException.class,
                () -> weatherService.weatherFor(27.93, -15.39, departure));
        org.junit.jupiter.api.Assertions.assertThrows(WeatherServiceException.class,
                () -> weatherService.weatherFor(27.93, -15.39, departure));
        server.verify();
    }

    @Test
    void oneRequestServesEveryHourOfTheDayAndNearbyPoints() {
        RestClient.Builder restClientBuilder = RestClient.builder().baseUrl("https://api.open-meteo.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(restClientBuilder).build();
        OpenMeteoWeatherService weatherService = new OpenMeteoWeatherService(
                restClientBuilder.build(),
                new MockWeatherService()
        );
        // Se pide la celda redondeada, no la coordenada exacta.
        server.expect(requestTo(containsString("/v1/forecast")))
                .andExpect(queryParam("latitude", "27.9"))
                .andExpect(queryParam("longitude", "-15.4"))
                .andRespond(withSuccess(TWO_HOUR_FORECAST, MediaType.APPLICATION_JSON));

        WeatherData nine = weatherService.weatherFor(27.93, -15.39, LocalDateTime.parse("2026-08-25T09:10"));
        WeatherData ten = weatherService.weatherFor(27.91, -15.41, LocalDateTime.parse("2026-08-25T10:05"));

        assertEquals(12.0, nine.windKmh(), 0.01);
        assertEquals(18.5, ten.windKmh(), 0.01);
        server.verify();
    }

    @Test
    void cachedForecastExpiresAfterHalfAnHour() {
        RestClient.Builder restClientBuilder = RestClient.builder().baseUrl("https://api.open-meteo.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(restClientBuilder).build();
        MutableClock clock = new MutableClock(Instant.parse("2026-08-25T08:00:00Z"));
        OpenMeteoWeatherService weatherService = new OpenMeteoWeatherService(
                restClientBuilder.build(),
                new MockWeatherService(),
                clock
        );
        server.expect(ExpectedCount.twice(), requestTo(containsString("/v1/forecast")))
                .andRespond(withSuccess(TWO_HOUR_FORECAST, MediaType.APPLICATION_JSON));
        LocalDateTime departure = LocalDateTime.parse("2026-08-25T10:00");

        weatherService.weatherFor(28.0, -15.0, departure);
        clock.advance(Duration.ofMinutes(20));
        weatherService.weatherFor(28.0, -15.0, departure);
        clock.advance(Duration.ofMinutes(15));
        weatherService.weatherFor(28.0, -15.0, departure);

        server.verify();
    }

    @Test
    void prefetchDownloadsEachDistinctCellOnceSoLaterLookupsHitTheCache() {
        RestClient.Builder restClientBuilder = RestClient.builder().baseUrl("https://api.open-meteo.com");
        MockRestServiceServer server = MockRestServiceServer.bindTo(restClientBuilder).ignoreExpectOrder(true).build();
        OpenMeteoWeatherService weatherService = new OpenMeteoWeatherService(
                restClientBuilder.build(),
                new MockWeatherService()
        );
        server.expect(ExpectedCount.times(2), requestTo(containsString("/v1/forecast")))
                .andRespond(withSuccess(TWO_HOUR_FORECAST, MediaType.APPLICATION_JSON));
        List<Waypoint> points = List.of(
                new Waypoint("A", 27.93, -15.39),
                new Waypoint("A cerca", 27.91, -15.41),
                new Waypoint("B", 28.15, -15.45)
        );

        weatherService.prefetch(points, LocalDate.parse("2026-08-25"));
        for (Waypoint point : points) {
            weatherService.weatherFor(point.latitude(), point.longitude(), LocalDateTime.parse("2026-08-25T10:00"));
        }

        server.verify();
    }

    private static final String TWO_HOUR_FORECAST = """
            {
              "hourly": {
                "time": ["2026-08-25T09:00", "2026-08-25T10:00"],
                "temperature_2m": [22.5, 23.7],
                "wind_speed_10m": [12.0, 18.5],
                "cloud_cover": [35.0, 42.0],
                "precipitation_probability": [5.0, 10.0],
                "visibility": [24000.0, 18000.0]
              }
            }
            """;

    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private FlightRoute route() {
        return new FlightRoute(
                "test-route",
                "Test route",
                "Test route",
                RouteType.PREDEFINED,
                new Airport("TEST", "Test Airport", 28.0, -15.0),
                List.of(),
                List.of("coast"),
                0.0,
                0.0,
                80.0
        );
    }
}
