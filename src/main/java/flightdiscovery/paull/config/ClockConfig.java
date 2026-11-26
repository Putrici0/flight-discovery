package flightdiscovery.paull.config;

import java.time.Clock;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import flightdiscovery.paull.domain.sun.SolarPositionService;

/**
 * Reloj de la aplicacion en hora local de Canarias. Se inyecta en lugar de llamar a
 * LocalDateTime.now() para que la hora por defecto sea la del aerodromo (no la del
 * servidor) y para que los tests puedan fijar la hora.
 */
@Configuration
public class ClockConfig {

    @Bean
    public Clock clock() {
        return Clock.system(SolarPositionService.DEFAULT_ZONE);
    }
}
