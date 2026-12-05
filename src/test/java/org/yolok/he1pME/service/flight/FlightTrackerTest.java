package org.yolok.he1pME.service.flight;

import net.dv8tion.jda.api.entities.MessageEmbed;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.reactive.function.client.WebClient;
import org.yolok.he1pME.model.FlightDeal;
import org.yolok.he1pME.model.FlightRouteConfig;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FlightTrackerTest {

    @Test
    void parseRoutes_supportsRoundTripOneWayAndSkipsInvalid() {
        String raw = "tpe-nrt:2026-04-01:2026-04-07:12000, TPE-KIX:2026-05-01::6000, TPE-FUK:2026-06-01:, TPE-ICN:2026/04/01:8000, TPE-OKA:2026-05-10:2026-05-01:8000, invalid-entry";
        List<FlightRouteConfig> routes = FlightRouteConfig.parseRoutes(raw);

        assertEquals(3, routes.size());
        assertTrue(FlightRouteConfig.isValidDateOrder("2027-04-01", "2027-04-07"));
        assertFalse(FlightRouteConfig.isValidDateOrder("2027-04-07", "2027-04-01"));
        assertFalse(FlightRouteConfig.isValidDateOrder("2027/04/01", null));
        assertFalse(FlightRouteConfig.isNotPastDate("2020-01-01"));

        FlightRouteConfig r1 = routes.get(0);
        assertEquals("TPE", r1.getOrigin());
        assertEquals("NRT", r1.getDestination());
        assertEquals("2026-04-01", r1.getOutboundDate());
        assertEquals("2026-04-07", r1.getReturnDate());
        assertEquals(new BigDecimal("12000"), r1.getMaxPrice());
        assertTrue(r1.isRoundTrip());

        FlightRouteConfig r2 = routes.get(1);
        assertEquals("TPE", r2.getOrigin());
        assertEquals("KIX", r2.getDestination());
        assertNull(r2.getReturnDate());
        assertEquals(new BigDecimal("6000"), r2.getMaxPrice());
        assertFalse(r2.isRoundTrip());

        FlightRouteConfig r3 = routes.get(2);
        assertEquals("FUK", r3.getDestination());
        assertNull(r3.getMaxPrice());
    }

    @Test
    void serpApiParseResponse_picksCheapestAcrossBestAndOtherFlights() {
        SerpApiFlightProvider provider = new SerpApiFlightProvider(WebClient.builder().build());
        FlightRouteConfig route = FlightRouteConfig.parseSingleRoute("TPE-NRT:2026-04-01:2026-04-07:12000");

        String json = """
                {
                  "search_metadata": {
                    "google_flights_url": "https://www.google.com/travel/flights?tfs=abc"
                  },
                  "best_flights": [
                    {
                      "price": 13500,
                      "total_duration": 210,
                      "flights": [{"airline": "EVA Air"}]
                    }
                  ],
                  "other_flights": [
                    {
                      "price": 9800,
                      "total_duration": 290,
                      "flights": [{"airline": "Peach"}, {"airline": "Peach"}],
                      "layovers": [{"name": "OKA"}]
                    }
                  ]
                }
                """;

        FlightDeal deal = provider.parseResponse(json, route, "TWD");
        assertNotNull(deal);
        assertEquals(new BigDecimal("9800"), deal.getPrice());
        assertEquals("Peach", deal.getAirline());
        assertEquals(1, deal.getStops());
        assertEquals(290, deal.getDurationMinutes());
        assertEquals("https://www.google.com/travel/flights?tfs=abc", deal.getBookingUrl());
        assertEquals("serpapi", deal.getProvider());
    }

    @Test
    void amadeusParseResponse_picksCheapestAndResolvesCarrier() {
        AmadeusFlightProvider provider = new AmadeusFlightProvider(WebClient.builder().build());
        FlightRouteConfig route = FlightRouteConfig.parseSingleRoute("TPE-NRT:2026-04-01:2026-04-07:12000");

        String json = """
                {
                  "data": [
                    {
                      "price": {"currency": "TWD", "grandTotal": "14200.00"},
                      "validatingAirlineCodes": ["BR"],
                      "itineraries": [{"duration": "PT3H15M", "segments": [{}]}]
                    },
                    {
                      "price": {"currency": "TWD", "grandTotal": "10500.00"},
                      "validatingAirlineCodes": ["MM"],
                      "itineraries": [{"duration": "PT3H30M", "segments": [{}]}]
                    }
                  ],
                  "dictionaries": {
                    "carriers": {
                      "BR": "EVA AIR",
                      "MM": "PEACH AVIATION"
                    }
                  }
                }
                """;

        FlightDeal deal = provider.parseResponse(json, route, "TWD");
        assertNotNull(deal);
        assertEquals(new BigDecimal("10500.00"), deal.getPrice());
        assertEquals("PEACH AVIATION", deal.getAirline());
        assertEquals(0, deal.getStops());
        assertEquals(210, deal.getDurationMinutes());
        assertEquals("amadeus", deal.getProvider());
    }

    @Test
    void flightService_checksBudgetAndTracksLowestPrice() {
        SerpApiFlightProvider serpApi = new SerpApiFlightProvider(WebClient.builder().build());
        AmadeusFlightProvider amadeus = new AmadeusFlightProvider(WebClient.builder().build());
        ReflectionTestUtils.setField(serpApi, "apiKey", "test-key");

        FlightService service = new FlightService(List.of(serpApi, amadeus));
        ReflectionTestUtils.setField(service, "configuredProvider", "serpapi");

        FlightRouteConfig route = FlightRouteConfig.parseSingleRoute("TPE-NRT:2026-04-01:2026-04-07:12000");
        FlightDeal cheapDeal = FlightDeal.builder()
                .origin("TPE")
                .destination("NRT")
                .outboundDate("2026-04-01")
                .returnDate("2026-04-07")
                .price(new BigDecimal("11000"))
                .currency("TWD")
                .airline("Starlux")
                .stops(0)
                .durationMinutes(195)
                .provider("serpapi")
                .build();

        assertTrue(service.isWithinBudget(cheapDeal, route));
        assertFalse(service.updateLowestPriceCache(route.getRouteKey(), new BigDecimal("11000")));
        assertTrue(service.updateLowestPriceCache(route.getRouteKey(), new BigDecimal("9500")));

        MessageEmbed embed = service.buildDealEmbed(cheapDeal, route, true);
        assertNotNull(embed);
        assertTrue(embed.getTitle().contains("TPE → NRT"));
    }
}
