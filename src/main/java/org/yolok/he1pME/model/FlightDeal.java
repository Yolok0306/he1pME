package org.yolok.he1pME.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

/**
 * Represents the cheapest flight offer returned by a flight price provider.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class FlightDeal {

    private String origin;

    private String destination;

    private String outboundDate;

    private String returnDate;

    private BigDecimal price;

    private String currency;

    private String airline;

    private int stops;

    private Integer durationMinutes;

    private String bookingUrl;

    private String provider;
}
