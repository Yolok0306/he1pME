package org.yolok.he1pME.service.flight;

import org.yolok.he1pME.model.FlightDeal;
import org.yolok.he1pME.model.FlightRouteConfig;
import reactor.core.publisher.Mono;

/**
 * Strategy interface for querying flight prices from external providers.
 */
public interface FlightPriceProvider {

    /**
     * Provider identifier matching {@code flight.provider} (e.g. {@code serpapi}, {@code amadeus}).
     */
    String getProviderName();

    /**
     * Returns whether required credentials for this provider are configured.
     */
    boolean isConfigured();

    /**
     * Searches for the cheapest flight offer for the given route.
     */
    Mono<FlightDeal> searchCheapestFlight(FlightRouteConfig route, String currency);
}
