package org.yolok.he1pME.service.flight;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.json.JSONArray;
import org.json.JSONObject;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.reactive.function.BodyInserters;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.util.UriComponentsBuilder;
import org.yolok.he1pME.model.FlightDeal;
import org.yolok.he1pME.model.FlightRouteConfig;
import reactor.core.publisher.Mono;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Flight price provider backed by Amadeus Self-Service Flight Offers Search API.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AmadeusFlightProvider implements FlightPriceProvider {

    private final WebClient webClient;

    @Value("${flight.amadeus.client-id}")
    private String clientId;

    @Value("${flight.amadeus.client-secret}")
    private String clientSecret;

    @Value("${flight.amadeus.base-url}")
    private String baseUrl;

    private volatile String accessToken;

    @Override
    public String getProviderName() {
        return "amadeus";
    }

    @Override
    public boolean isConfigured() {
        return StringUtils.isNotBlank(clientId) && StringUtils.isNotBlank(clientSecret);
    }

    @Override
    public Mono<FlightDeal> searchCheapestFlight(FlightRouteConfig route, String currency) {
        if (!isConfigured()) {
            return Mono.empty();
        }

        Mono<Boolean> tokenReady = StringUtils.isNotBlank(accessToken)
                ? Mono.just(true)
                : refreshAccessToken();

        return tokenReady
                .filter(Boolean::booleanValue)
                .flatMap(ready -> callOffersApi(route, currency, true))
                .flatMap(body -> Mono.justOrEmpty(parseResponse(body, route, currency)))
                .doOnError(e -> log.error("Amadeus flight search failed for {}: ", route.getRouteKey(), e))
                .onErrorResume(e -> Mono.empty());
    }

    private Mono<String> callOffersApi(FlightRouteConfig route, String currency, boolean allowRetry) {
        UriComponentsBuilder builder = UriComponentsBuilder.fromHttpUrl(baseUrl)
                .path("/v2/shopping/flight-offers")
                .queryParam("originLocationCode", route.getOrigin())
                .queryParam("destinationLocationCode", route.getDestination())
                .queryParam("departureDate", route.getOutboundDate())
                .queryParam("adults", 1)
                .queryParam("currencyCode", currency)
                .queryParam("max", 5);

        if (route.isRoundTrip()) {
            builder.queryParam("returnDate", route.getReturnDate());
        }

        URI uri = builder.build().toUri();
        return webClient.get()
                .uri(uri)
                .header("Authorization", "Bearer " + accessToken)
                .retrieve()
                .onStatus(status -> status.value() == 401, response -> Mono.error(new RuntimeException("Unauthorized")))
                .bodyToMono(String.class)
                .onErrorResume(e -> {
                    if ("Unauthorized".equals(e.getMessage()) && allowRetry) {
                        return refreshAccessToken()
                                .filter(Boolean::booleanValue)
                                .flatMap(ok -> callOffersApi(route, currency, false));
                    }
                    return Mono.error(e);
                });
    }

    private Mono<Boolean> refreshAccessToken() {
        URI uri = UriComponentsBuilder.fromHttpUrl(baseUrl)
                .path("/v1/security/oauth2/token")
                .build()
                .toUri();

        MultiValueMap<String, String> formData = new LinkedMultiValueMap<>();
        formData.add("grant_type", "client_credentials");
        formData.add("client_id", clientId);
        formData.add("client_secret", clientSecret);

        return webClient.post()
                .uri(uri)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(BodyInserters.fromFormData(formData))
                .retrieve()
                .bodyToMono(String.class)
                .map(body -> {
                    JSONObject json = new JSONObject(body);
                    accessToken = json.optString("access_token");
                    return StringUtils.isNotBlank(accessToken);
                })
                .onErrorResume(e -> {
                    log.error("Failed to refresh Amadeus access token: ", e);
                    return Mono.just(false);
                });
    }

    FlightDeal parseResponse(String responseBody, FlightRouteConfig route, String currency) {
        if (StringUtils.isBlank(responseBody)) {
            return null;
        }

        JSONObject root = new JSONObject(responseBody);
        JSONArray data = root.optJSONArray("data");
        if (data == null || data.isEmpty()) {
            return null;
        }

        JSONObject dictionaries = root.optJSONObject("dictionaries");
        JSONObject carriers = dictionaries != null ? dictionaries.optJSONObject("carriers") : null;

        JSONObject cheapestOffer = null;
        BigDecimal cheapestPrice = null;

        for (int i = 0; i < data.length(); i++) {
            JSONObject offer = data.optJSONObject(i);
            if (offer == null) {
                continue;
            }

            JSONObject priceObj = offer.optJSONObject("price");
            if (priceObj == null || !priceObj.has("grandTotal")) {
                continue;
            }

            BigDecimal price = new BigDecimal(priceObj.getString("grandTotal"));
            if (cheapestPrice == null || price.compareTo(cheapestPrice) < 0) {
                cheapestPrice = price;
                cheapestOffer = offer;
            }
        }

        if (cheapestOffer == null) {
            return null;
        }

        JSONObject priceObj = cheapestOffer.getJSONObject("price");
        String resolvedCurrency = StringUtils.defaultIfBlank(priceObj.optString("currency"), currency);
        String airline = extractAirlines(cheapestOffer, carriers);

        int stops = 0;
        Integer durationMinutes = null;
        JSONArray itineraries = cheapestOffer.optJSONArray("itineraries");
        if (itineraries != null && !itineraries.isEmpty()) {
            JSONObject outbound = itineraries.optJSONObject(0);
            if (outbound != null) {
                JSONArray segments = outbound.optJSONArray("segments");
                if (segments != null && !segments.isEmpty()) {
                    stops = Math.max(0, segments.length() - 1);
                }
                String durationIso = StringUtils.trimToNull(outbound.optString("duration"));
                if (durationIso != null) {
                    try {
                        durationMinutes = (int) Duration.parse(durationIso).toMinutes();
                    } catch (Exception ignored) {
                        // Ignore unparseable duration
                    }
                }
            }
        }

        String fallbackUrl = buildGoogleFlightsFallbackUrl(route);
        return FlightDeal.builder()
                .origin(route.getOrigin())
                .destination(route.getDestination())
                .outboundDate(route.getOutboundDate())
                .returnDate(route.getReturnDate())
                .price(cheapestPrice)
                .currency(resolvedCurrency)
                .airline(StringUtils.defaultIfBlank(airline, "Unknown"))
                .stops(stops)
                .durationMinutes(durationMinutes)
                .bookingUrl(fallbackUrl)
                .provider(getProviderName())
                .build();
    }

    private String extractAirlines(JSONObject offer, JSONObject carriers) {
        JSONArray codes = offer.optJSONArray("validatingAirlineCodes");
        if (codes == null || codes.isEmpty()) {
            return null;
        }

        Set<String> names = new LinkedHashSet<>();
        for (int i = 0; i < codes.length(); i++) {
            String code = codes.optString(i);
            if (StringUtils.isBlank(code)) {
                continue;
            }

            String name = carriers != null ? carriers.optString(code, code) : code;
            names.add(name);
        }
        return String.join(" / ", names);
    }

    private String buildGoogleFlightsFallbackUrl(FlightRouteConfig route) {
        String query = route.isRoundTrip()
                ? String.format("Flights to %s from %s on %s through %s",
                        route.getDestination(), route.getOrigin(), route.getOutboundDate(), route.getReturnDate())
                : String.format("One way flights to %s from %s on %s",
                        route.getDestination(), route.getOrigin(), route.getOutboundDate());
        return UriComponentsBuilder.fromHttpUrl("https://www.google.com/travel/flights")
                .queryParam("q", query)
                .build()
                .toUriString();
    }
}
