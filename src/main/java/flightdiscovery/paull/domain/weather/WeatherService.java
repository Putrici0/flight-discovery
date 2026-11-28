package flightdiscovery.paull.domain.weather;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;

import flightdiscovery.paull.domain.model.FlightRoute;
import flightdiscovery.paull.domain.model.WeatherData;
import flightdiscovery.paull.domain.model.Waypoint;

public interface WeatherService {

    WeatherData weatherFor(FlightRoute route);

    default WeatherData weatherFor(FlightRoute route, LocalDateTime plannedDepartureDateTime) {
        return weatherFor(route);
    }

    WeatherData weatherFor(double latitude, double longitude, LocalDateTime plannedDepartureDateTime);

    /**
     * Precarga la prevision de varios puntos para un dia, para que las consultas posteriores no
     * esperen una a una a la red. Por defecto no hace nada (proveedores locales).
     */
    default void prefetch(Collection<Waypoint> points, LocalDate date) {
    }
}
