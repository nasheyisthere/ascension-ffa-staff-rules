package com.ascensionffa.ping.paper;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Read-only aggregate ping endpoint for a Paper/Spigot server.
 * Player names, UUIDs, and IP addresses are deliberately never exposed.
 */
public final class AscensionPlayerPing extends JavaPlugin {
    private final AtomicReference<PingSnapshot> snapshot = new AtomicReference<>(PingSnapshot.empty());
    private HttpServer httpServer;
    private ExecutorService httpExecutor;
    private BukkitTask sampler;
    private String allowedOrigin;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        allowedOrigin = getConfig().getString("allowed-origin", "https://nasheyisthere.github.io");
        refreshSnapshot();

        long interval = Math.max(1L, getConfig().getLong("sample-refresh-ticks", 20L));
        sampler = Bukkit.getScheduler().runTaskTimer(this, this::refreshSnapshot, 1L, interval);
        startHttpServer();
    }

    @Override
    public void onDisable() {
        if (sampler != null) {
            sampler.cancel();
        }
        if (httpServer != null) {
            httpServer.stop(0);
        }
        if (httpExecutor != null) {
            httpExecutor.shutdownNow();
        }
    }

    private void refreshSnapshot() {
        List<Integer> values = new ArrayList<>();
        for (Player player : Bukkit.getOnlinePlayers()) {
            int ping = player.getPing();
            if (ping >= 0) {
                values.add(ping);
            }
        }

        long sum = 0L;
        int min = Integer.MAX_VALUE;
        int max = Integer.MIN_VALUE;
        for (int ping : values) {
            sum += ping;
            min = Math.min(min, ping);
            max = Math.max(max, ping);
        }

        int online = Bukkit.getOnlinePlayers().size();
        if (values.isEmpty()) {
            snapshot.set(new PingSnapshot(online, null, null, null, 0, Instant.now().toString()));
        } else {
            long average = Math.round((double) sum / values.size());
            snapshot.set(new PingSnapshot(online, average, min, max, values.size(), Instant.now().toString()));
        }
    }

    private void startHttpServer() {
        String bindAddress = getConfig().getString("bind-address", "127.0.0.1");
        int port = getConfig().getInt("port", 8765);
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
            getLogger().info("Player ping API listening on " + bindAddress + ":" + port + "/api/ping");
            getLogger().info("Expose this endpoint through HTTPS before connecting it to the public website.");
        } catch (IOException | IllegalArgumentException exception) {
            getLogger().severe("Could not start player ping API: " + exception.getMessage());
            getLogger().severe("Check bind-address/port and make sure the port is available.");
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
            Integer minPingMs,
            Integer maxPingMs,
            int sampleCount,
            String updatedAt
    ) {
        static PingSnapshot empty() {
            return new PingSnapshot(0, null, null, null, 0, Instant.now().toString());
        }

        String toJson() {
            return "{"
                    + "\"source\":\"paper-spigot\","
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
