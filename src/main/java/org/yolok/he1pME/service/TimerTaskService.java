package org.yolok.he1pME.service;

import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.yolok.he1pME.service.flight.FlightService;

@Service
@RequiredArgsConstructor
public class TimerTaskService {

    private final YouTubeService youtubeService;

    private final TwitchService twitchService;

    private final FlightService flightService;

    @Scheduled(initialDelay = 5000, fixedDelayString = "${frequency}")
    public void doTask() {
        youtubeService.execute();
        twitchService.execute();
    }

    @Scheduled(cron = "${flight.cron}", zone = "${flight.timezone}")
    public void doFlightTask() {
        flightService.execute();
    }
}
