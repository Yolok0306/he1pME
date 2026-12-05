package org.yolok.he1pME.service.flight;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.json.JSONArray;
import org.json.JSONObject;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.util.UriComponentsBuilder;
import org.yolok.he1pME.model.FlightDeal;
import org.yolok.he1pME.model.FlightRouteConfig;
import reactor.core.publisher.Mono;

import java.math.BigDecimal;
import java.net.URI;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Flight price provider backed by SerpApi Google Flights API.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SerpApiFlightProvider implements FlightPriceProvider {

    private final WebClient webClient;

    @Value("${flight.serpapi.api-key}")
    private String apiKey;

    @Value("${flight.serpapi.base-url}")
    private String baseUrl;

    @Override
    public String getProviderName() {
        return "serpapi";
    }

    @Override
    public boolean isConfigured() {
        return StringUtils.isNotBlank(apiKey);
    }

    @Override
    public Mono<FlightDeal> searchCheapestFlight(FlightRouteConfig route, String currency) {
        if (!isConfigured()) {
            return Mono.empty();
        }

        UriComponentsBuilder builder = UriComponentsBuilder.fromHttpUrl(baseUrl)
                .queryParam("engine", "google_flights")
                .queryParam("departure_id", route.getOrigin())
                .queryParam("arrival_id", route.getDestination())
                .queryParam("outbound_date", route.getOutboundDate())
                .queryParam("type", route.isRoundTrip() ? "1" : "2")
                .queryParam("currency", currency)
                .queryParam("hl", "en")
                .queryParam("api_key", apiKey);

        if (route.isRoundTrip()) {
            builder.queryParam("return_date", route.getReturnDate());
        }

        URI uri = builder.build().toUri();
        return webClient.get()
                .uri(uri)
                .retrieve()
                .bodyToMono(String.class)
                .flatMap(body -> Mono.justOrEmpty(parseResponse(body, route, currency)))
                .doOnError(e -> log.error("SerpApi flight search failed for {}: ", route.getRouteKey(), e))
                .onErrorResume(e -> Mono.empty());
    }

    FlightDeal parseResponse(String responseBody, FlightRouteConfig route, String currency) {
        if (StringUtils.isBlank(responseBody)) {
            return null;
        }

        JSONObject root = new JSONObject(responseBody);
        String bookingUrl = null;
        JSONObject metadata = root.optJSONObject("search_metadata");
        if (metadata != null) {
            bookingUrl = StringUtils.trimToNull(metadata.optString("google_flights_url"));
        }

        JSONObject cheapestOption = findCheapestOption(root.optJSONArray("best_flights"), null);
        cheapestOption = findCheapestOption(root.optJSONArray("other_flights"), cheapestOption);

        if (cheapestOption == null || !cheapestOption.has("price")) {
            return null;
        }

        BigDecimal price = new BigDecimal(cheapestOption.get("price").toString());
        Integer totalDuration = cheapestOption.has("total_duration")
                ? cheapestOption.optInt("total_duration")
                : null;

        JSONArray flights = cheapestOption.optJSONArray("flights");
        String airline = extractAirlines(flights);
        int stops = flights != null && flights.length() > 0 ? Math.max(0, flights.length() - 1) : 0;
        if (cheapestOption.has("layovers")) {
            JSONArray layovers = cheapestOption.optJSONArray("layovers");
            if (layovers != null) {
                stops = layovers.length();
            }
        }

        return FlightDeal.builder()
                .origin(route.getOrigin())
                .destination(route.getDestination())
                .outboundDate(route.getOutboundDate())
                .returnDate(route.getReturnDate())
                .price(price)
                .currency(currency)
                .airline(StringUtils.defaultIfBlank(airline, "Unknown"))
                .stops(stops)
                .durationMinutes(totalDuration)
                .bookingUrl(bookingUrl)
                .provider(getProviderName())
                .build();
    }

    private JSONObject findCheapestOption(JSONArray array, JSONObject currentBest) {
        if (array == null) {
            return currentBest;
        }

        BigDecimal bestPrice = currentBest != null && currentBest.has("price")
                ? new BigDecimal(currentBest.get("price").toString())
                : null;

        for (int i = 0; i < array.length(); i++) {
            JSONObject candidate = array.optJSONObject(i);
            if (candidate == null || !candidate.has("price")) {
                continue;
            }

            BigDecimal candidatePrice = new BigDecimal(candidate.get("price").toString());
            if (bestPrice == null || candidatePrice.compareTo(bestPrice) < 0) {
                bestPrice = candidatePrice;
                currentBest = candidate;
            }
        }
        return currentBest;
    }

    private String extractAirlines(JSONArray flights) {
        if (flights == null || flights.isEmpty()) {
            return null;
        }

        Set<String> airlines = new LinkedHashSet<>();
        for (int i = 0; i < flights.length(); i++) {
            JSONObject leg = flights.optJSONObject(i);
            if (leg != null) {
                String name = StringUtils.trimToNull(leg.optString("airline"));
                if (name != null) {
                    airlines.add(name);
                }
            }
        }
        return String.join(" / ", airlines);
    }
}
