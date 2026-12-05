package org.yolok.he1pME.service.flight;

import lombok.extern.slf4j.Slf4j;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.yolok.he1pME.model.FlightDeal;
import org.yolok.he1pME.model.FlightRouteConfig;
import org.yolok.he1pME.util.CommonUtil;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

import java.awt.*;
import java.math.BigDecimal;
import java.text.NumberFormat;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Coordinates scheduled flight price checks and sends Discord notifications for cheap deals.
 */
@Slf4j
@Service
public class FlightService {

    private static final Color DEAL_COLOR = new Color(46, 204, 113);
    private static final Color NEW_LOW_COLOR = new Color(241, 196, 15);

    private final List<FlightPriceProvider> providers;
    private final Map<String, BigDecimal> lowestPriceCache = new ConcurrentHashMap<>();
    private final AtomicBoolean isExecuting = new AtomicBoolean(false);

    @Value("${flight.enabled}")
    private boolean enabled;

    @Value("${flight.provider}")
    private String configuredProvider;

    @Value("${flight.channel-id}")
    private String channelId;

    @Value("${flight.user-id}")
    private String userId;

    @Value("${flight.currency}")
    private String currency;

    @Value("${flight.routes}")
    private String rawRoutes;

    public FlightService(List<FlightPriceProvider> providers) {
        this.providers = providers;
    }

    public void execute() {
        if (!enabled) {
            return;
        }

        if (!hasValidDiscordTarget()) {
            log.warn("FlightService is enabled, but neither flight.channel-id nor flight.user-id is configured.");
            return;
        }

        List<FlightRouteConfig> routes = getConfiguredRoutes();
        if (routes.isEmpty()) {
            log.warn("FlightService is enabled, but no valid routes found in flight.routes.");
            return;
        }

        if (!isExecuting.compareAndSet(false, true)) {
            return;
        }

        checkRoutes(routes)
                .doFinally(signal -> isExecuting.set(false))
                .subscribeOn(Schedulers.boundedElastic())
                .subscribe(
                        deal -> {},
                        e -> log.error("FlightService check failed: ", e)
                );
    }

    private Flux<FlightDeal> checkRoutes(List<FlightRouteConfig> routes) {
        FlightPriceProvider provider = resolveProvider();
        if (provider == null) {
            log.warn("No configured FlightPriceProvider found for '{}'.", configuredProvider);
            return Flux.empty();
        }

        return Flux.fromIterable(routes)
                .filter(route -> FlightRouteConfig.isNotPastDate(route.getOutboundDate()))
                .delayElements(Duration.ofMillis(500))
                .concatMap(route -> provider.searchCheapestFlight(route, currency)
                        .filter(deal -> isWithinBudget(deal, route))
                        .doOnNext(deal -> {
                            boolean isNewLow = updateLowestPriceCache(route.getRouteKey(), deal.getPrice());
                            sendDealNotification(deal, route, isNewLow);
                        }));
    }

    public List<FlightRouteConfig> getConfiguredRoutes() {
        return FlightRouteConfig.parseRoutes(rawRoutes);
    }

    FlightPriceProvider resolveProvider() {
        for (FlightPriceProvider provider : providers) {
            if (provider.getProviderName().equalsIgnoreCase(configuredProvider) && provider.isConfigured()) {
                return provider;
            }
        }
        for (FlightPriceProvider provider : providers) {
            if (provider.isConfigured()) {
                log.warn("Configured provider '{}' is not ready; falling back to '{}'.",
                        configuredProvider, provider.getProviderName());
                return provider;
            }
        }
        return null;
    }

    boolean isWithinBudget(FlightDeal deal, FlightRouteConfig route) {
        if (deal == null || deal.getPrice() == null) {
            return false;
        }

        if (route.getMaxPrice() == null) {
            return true;
        }

        return deal.getPrice().compareTo(route.getMaxPrice()) <= 0;
    }

    boolean updateLowestPriceCache(String routeKey, BigDecimal price) {
        BigDecimal previous = lowestPriceCache.get(routeKey);
        if (previous == null || price.compareTo(previous) < 0) {
            lowestPriceCache.put(routeKey, price);
            return previous != null;
        }

        return false;
    }

    public MessageEmbed buildDealEmbed(FlightDeal deal, FlightRouteConfig route, boolean isNewLow) {
        String tripType = route.isRoundTrip() ? "來回" : "單程";
        String dateRange = route.isRoundTrip()
                ? deal.getOutboundDate() + " ~ " + deal.getReturnDate()
                : deal.getOutboundDate();

        String titlePrefix = isNewLow ? "🔥 歷史新低價機票！" : "✈️ 便宜機票通知";
        String title = String.format("%s %s → %s（%s）",
                titlePrefix, deal.getOrigin(), deal.getDestination(), tripType);

        String formattedPrice = formatPrice(deal.getPrice(), deal.getCurrency());
        String stopsText = deal.getStops() == 0 ? "直飛" : "轉機 " + deal.getStops() + " 次";
        String durationText = formatDuration(deal.getDurationMinutes());

        EmbedBuilder builder = new EmbedBuilder()
                .setTitle(title, deal.getBookingUrl())
                .setColor(isNewLow ? NEW_LOW_COLOR : DEAL_COLOR)
                .addField("最低票價", formattedPrice, true)
                .addField("航空公司", deal.getAirline(), true)
                .addField("轉機次數", stopsText, true)
                .addField("日期", dateRange, true);

        if (durationText != null) {
            builder.addField("總飛行時間", durationText, true);
        }
        if (route.getMaxPrice() != null) {
            builder.addField("設定預算上限", formatPrice(route.getMaxPrice(), deal.getCurrency()), true);
        }

        builder.setFooter("資料來源: " + deal.getProvider())
                .setTimestamp(Instant.now());

        return builder.build();
    }

    private void sendDealNotification(FlightDeal deal, FlightRouteConfig route, boolean isNewLow) {
        if (CommonUtil.JDA == null) {
            return;
        }

        MessageEmbed embed = buildDealEmbed(deal, route, isNewLow);

        if (isValidDiscordId(channelId)) {
            String targetChannelId = channelId.trim();
            MessageChannel channel = CommonUtil.JDA.getChannelById(MessageChannel.class, targetChannelId);
            if (channel == null) {
                log.warn("Discord channel {} not found for flight notification.", targetChannelId);
            } else {
                channel.sendMessageEmbeds(embed).queue(null,
                        e -> log.error("Failed to send flight notification to channel {}: ", targetChannelId, e));
            }
        }

        if (StringUtils.isNotBlank(userId)) {
            for (String rawId : userId.split(",")) {
                String targetUserId = rawId.trim();
                if (!isValidDiscordId(targetUserId)) {
                    continue;
                }

                CommonUtil.JDA.openPrivateChannelById(targetUserId).queue(
                        privateChannel -> privateChannel.sendMessageEmbeds(embed).queue(null,
                                e -> log.error("Failed to send flight DM to user {}: ", targetUserId, e)),
                        e -> log.error("Failed to open DM channel for user {}: ", targetUserId, e)
                );
            }
        }
    }

    private boolean hasValidDiscordTarget() {
        if (isValidDiscordId(channelId)) {
            return true;
        }

        if (StringUtils.isBlank(userId)) {
            return false;
        }

        for (String rawId : userId.split(",")) {
            if (isValidDiscordId(rawId)) {
                return true;
            }
        }

        return false;
    }

    private boolean isValidDiscordId(String id) {
        return StringUtils.isNumeric(StringUtils.trimToEmpty(id)) && StringUtils.isNotBlank(id);
    }

    private String formatPrice(BigDecimal price, String currencyCode) {
        NumberFormat formatter = NumberFormat.getNumberInstance(Locale.TAIWAN);
        formatter.setMaximumFractionDigits(0);
        return currencyCode + " " + formatter.format(price);
    }

    private String formatDuration(Integer durationMinutes) {
        if (durationMinutes == null || durationMinutes <= 0) {
            return null;
        }

        int hours = durationMinutes / 60;
        int minutes = durationMinutes % 60;
        if (hours > 0 && minutes > 0) {
            return hours + " 小時 " + minutes + " 分";
        }

        if (hours > 0) {
            return hours + " 小時";
        }

        return minutes + " 分";
    }
}
