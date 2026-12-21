package com.ascensionffa.ping.velocity;

import com.google.inject.Inject;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.plugin.Plugin;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;

import org.slf4j.Logger;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Proxy-wide player ping endpoint for Velocity 4.x.
 * Reports aggregate ping only: no names, UUIDs, or IP addresses.
 */
@Plugin(
        id = "ascensionplayerping",
        name = "Ascension Player Ping",
        version = "1.0.0",
        description = "Publishes aggregate live player ping for the ASCENSION FFA website.",
        authors = {"Ascension FFA"}
)
public final class AscensionVelocityPing {
    private final ProxyServer proxy;
    private final Logger logger;
    private final Path dataDirectory;
    private final AtomicReference<PingSnapshot> snapshot = new AtomicReference<>(PingSnapshot.empty());

    private HttpServer httpServer;
    private ExecutorService httpExecutor;
    private ScheduledExecutorService sampler;
    private String allowedOrigin = "https://nasheyisthere.github.io";
    private String bindAddress = "127.0.0.1";
    private int port = 8765;

    @Inject
    public AscensionVelocityPing(ProxyServer proxy, Logger logger, @DataDirectory Path dataDirectory) {
        this.proxy = proxy;
        this.logger = logger;
        this.dataDirectory = dataDirectory;
    }

    @Subscribe
    public void onProxyInitialize(ProxyInitializeEvent event) {
        loadConfig();
        refreshSnapshot();
        sampler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "AscensionPlayerPing-Sampler");
            thread.setDaemon(true);
            return thread;
        });
        sampler.scheduleAtFixedRate(this::refreshSnapshot, 0L, 1L, TimeUnit.SECONDS);
        startHttpServer();
    }

    @Subscribe
    public void onProxyShutdown(ProxyShutdownEvent event) {
        if (sampler != null) {
            sampler.shutdownNow();
        }
        if (httpServer != null) {
            httpServer.stop(0);
        }
        if (httpExecutor != null) {
            httpExecutor.shutdownNow();
        }
    }

    private void loadConfig() {
        try {
            Files.createDirectories(dataDirectory);
            Path configFile = dataDirectory.resolve("config.properties");
            Properties properties = new Properties();
            if (Files.exists(configFile)) {
                try (var input = Files.newInputStream(configFile)) {
                    properties.load(input);
                }
            } else {
                properties.setProperty("bind-address", bindAddress);
                properties.setProperty("port", Integer.toString(port));
                properties.setProperty("allowed-origin", allowedOrigin);
                try (var output = Files.newOutputStream(configFile)) {
                    properties.store(output, "Ascension Player Ping - Velocity");
                }
            }
            bindAddress = properties.getProperty("bind-address", bindAddress).trim();
            port = Integer.parseInt(properties.getProperty("port", Integer.toString(port)).trim());
            allowedOrigin = properties.getProperty("allowed-origin", allowedOrigin).trim();
            if (port < 1 || port > 65535) {
                throw new IllegalArgumentException("port must be between 1 and 65535");
            }
        } catch (Exception exception) {
            logger.error("Could not load Ascension Player Ping configuration.", exception);
            throw new IllegalStateException(exception);
        }
    }

    private void refreshSnapshot() {
        List<Long> pings = new ArrayList<>();
        int online = 0;
        for (Player player : proxy.getAllPlayers()) {
            online++;
            long ping = player.getPing();
            if (ping >= 0L) {
                pings.add(ping);
            }
        }

        long sum = 0L;
        long min = Long.MAX_VALUE;
        long max = Long.MIN_VALUE;
        for (long ping : pings) {
            sum += ping;
            min = Math.min(min, ping);
            max = Math.max(max, ping);
        }

        if (pings.isEmpty()) {
            snapshot.set(new PingSnapshot(online, null, null, null, 0, Instant.now().toString()));
        } else {
            long average = Math.round((double) sum / pings.size());
            snapshot.set(new PingSnapshot(online, average, min, max, pings.size(), Instant.now().toString()));
        }
    }

    private void startHttpServer() {
        try {
            httpServer = HttpServer.create(new InetSocketAddress(bindAddress, port), 0);
            httpServer.createContext("/api/ping", this::handlePing);
            httpExecutor = Executors.newFixedThreadPool(2, runnable -> {
                Thread thread = new Thread(runnable, "AscensionPlayerPing-HTTP");
                thread.setDaemon(true);
                return thread;
            });
            httpServer.setExecutor(httpExecutor);
            httpServer.start();
            logger.info("Player ping API listening on {}:{}/api/ping", bindAddress, port);
            logger.info("Expose this endpoint through HTTPS before connecting it to the public website.");
        } catch (IOException | IllegalArgumentException exception) {
            logger.error("Could not start player ping API. Check bind-address/port and make sure the port is available.", exception);
        }
    }

    private void handlePing(HttpExchange exchange) throws IOException {
        addCorsHeaders(exchange.getResponseHeaders());
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store, max-age=0");

        if ("OPTIONS".equalsIgnoreCase(exchange.getRequestMethod())) {
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
            return;
        }
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            exchange.sendResponseHeaders(405, -1);
            exchange.close();
            return;
        }

        byte[] body = snapshot.get().toJson().getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(200, body.length);
        try (var output = exchange.getResponseBody()) {
            output.write(body);
        }
    }

    private void addCorsHeaders(Headers headers) {
        if (allowedOrigin != null && !allowedOrigin.isBlank()) {
            headers.set("Access-Control-Allow-Origin", allowedOrigin);
            headers.set("Vary", "Origin");
        }
        headers.set("Access-Control-Allow-Methods", "GET, OPTIONS");
        headers.set("Access-Control-Allow-Headers", "Content-Type");
    }

    private record PingSnapshot(
            int onlinePlayers,
            Long averagePingMs,
            Long minPingMs,
            Long maxPingMs,
            int sampleCount,
            String updatedAt
    ) {
        static PingSnapshot empty() {
            return new PingSnapshot(0, null, null, null, 0, Instant.now().toString());
        }

        String toJson() {
            return "{"
                    + "\"source\":\"velocity\","
                    + "\"onlinePlayers\":" + onlinePlayers + ","
                    + "\"averagePingMs\":" + (averagePingMs == null ? "null" : averagePingMs) + ","
                    + "\"minPingMs\":" + (minPingMs == null ? "null" : minPingMs) + ","
                    + "\"maxPingMs\":" + (maxPingMs == null ? "null" : maxPingMs) + ","
                    + "\"sampleCount\":" + sampleCount + ","
                    + "\"updatedAt\":\"" + updatedAt + "\""
                    + "}";
        }
    }
}
