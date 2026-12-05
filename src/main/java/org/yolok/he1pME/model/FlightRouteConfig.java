package org.yolok.he1pME.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.apache.commons.lang3.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Configuration for a single watched flight route.
 * Format in {@code flight.routes}: {@code ORIGIN-DEST:OUTBOUND[:RETURN]:MAX_PRICE}
 * Example: {@code TPE-NRT:2026-04-01:2026-04-07:12000,TPE-KIX:2026-05-01::6000}
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class FlightRouteConfig {

    private String origin;
    private String destination;
    private String outboundDate;
    private String returnDate;
    private BigDecimal maxPrice;

    public boolean isRoundTrip() {
        return StringUtils.isNotBlank(returnDate);
    }

    public String getRouteKey() {
        if (isRoundTrip()) {
            return origin + "-" + destination + ":" + outboundDate + ":" + returnDate;
        }

        return origin + "-" + destination + ":" + outboundDate;
    }

    /**
     * Parses a comma-separated route list string into {@link FlightRouteConfig} objects.
     * Invalid entries are skipped safely.
     */
    public static List<FlightRouteConfig> parseRoutes(String rawRoutes) {
        if (StringUtils.isBlank(rawRoutes)) {
            return Collections.emptyList();
        }

        List<FlightRouteConfig> result = new ArrayList<>();
        String[] entries = rawRoutes.split(",");
        for (String rawEntry : entries) {
            String entry = rawEntry.trim();
            if (entry.isEmpty()) {
                continue;
            }

            FlightRouteConfig config = parseSingleRoute(entry);
            if (config != null) {
                result.add(config);
            }
        }
        return result;
    }

    public static FlightRouteConfig parseSingleRoute(String entry) {
        String[] parts = entry.split(":", -1);
        if (parts.length < 3 || parts.length > 4) {
            return null;
        }

        String[] airports = parts[0].trim().toUpperCase().split("-");
        if (airports.length != 2 || airports[0].isBlank() || airports[1].isBlank()) {
            return null;
        }

        String outbound = parts[1].trim();
        if (outbound.isEmpty()) {
            return null;
        }

        String returnDate = null;
        String maxPriceRaw;
        if (parts.length == 3) {
            maxPriceRaw = parts[2].trim();
        } else {
            returnDate = StringUtils.trimToNull(parts[2]);
            maxPriceRaw = parts[3].trim();
        }

        if (!isValidDateOrder(outbound, returnDate)) {
            return null;
        }

        BigDecimal maxPrice = null;
        if (!maxPriceRaw.isEmpty()) {
            try {
                maxPrice = new BigDecimal(maxPriceRaw);
            } catch (NumberFormatException e) {
                return null;
            }
        }

        return FlightRouteConfig.builder()
                .origin(airports[0].trim())
                .destination(airports[1].trim())
                .outboundDate(outbound)
                .returnDate(returnDate)
                .maxPrice(maxPrice)
                .build();
    }

    public static boolean isValidDateOrder(String outboundDate, String returnDate) {
        try {
            LocalDate outbound = LocalDate.parse(outboundDate);
            if (StringUtils.isNotBlank(returnDate)) {
                LocalDate inbound = LocalDate.parse(returnDate);
                return !inbound.isBefore(outbound);
            }

            return true;
        } catch (DateTimeParseException e) {
            return false;
        }
    }

    public static boolean isNotPastDate(String outboundDate) {
        try {
            return !LocalDate.parse(outboundDate).isBefore(LocalDate.now());
        } catch (DateTimeParseException e) {
            return false;
        }
    }
}
