# ASCENSION FFA — Live Player Ping Plugins

These two plugins measure the **actual per-player Minecraft ping** inside the server software, then publish an aggregate average for the website. The endpoint deliberately contains no player names, UUIDs, or IP addresses.

## Choose one plugin

- **Paper/Spigot:** install `AscensionPlayerPing-PaperSpigot-1.0.0.jar` in the backend server's `plugins/` folder when players connect directly to that Paper/Spigot server.
- **Velocity 4.x:** install `AscensionPlayerPing-Velocity-1.0.0.jar` in the Velocity proxy's `plugins/` folder when players join through Velocity. This measures the player's estimated ping to the proxy and includes players across backend servers.

Do not install both plugins on the same machine/port. If your network uses Velocity in front of Paper/Spigot, use the Velocity plugin only for the network-wide average. Paper/Spigot can still host the game servers behind it.

The Paper/Spigot plugin targets the Spigot API 1.20.4 and Java 17 bytecode for compatibility with supported modern Paper/Spigot servers. The Velocity build targets Velocity 4.4.1 and Java 25. Velocity 4.x requires Java 25. If your proxy is Velocity 3.x, do not install the 4.x jar; request a Velocity 3-compatible build.

## Download the compiled JARs

The GitHub Actions workflow builds both plugins and uploads them as workflow artifacts:

1. Open the repository's **Actions** tab.
2. Select **Build ASCENSION Player Ping Plugins**.
3. Open the latest successful run.
4. Download the `AscensionPlayerPing-PaperSpigot` artifact or `AscensionPlayerPing-Velocity` artifact.

The first run starts automatically after these plugin files are pushed.

## API setup

Both plugins expose the same read-only endpoint:

```
http://127.0.0.1:8765/api/ping
```

The plugins sample ping about once per second. The response looks like:

```json
{
  "source": "paper-spigot",
  "onlinePlayers": 12,
  "averagePingMs": 48,
  "minPingMs": 21,
  "maxPingMs": 96,
  "sampleCount": 12,
  "updatedAt": "2026-12-22T12:00:00Z"
}
```

The public GitHub Pages site is HTTPS, so browsers will block a direct request to the plugin's plain HTTP endpoint. Put the plugin endpoint behind an HTTPS reverse proxy and route:

```
https://ascension.randombayan.com/api/ping
```

to:

```
http://127.0.0.1:8765/api/ping
```

Example Caddy route (merge this into your existing Caddy site; do not replace other website routes):

```caddy
ascension.randombayan.com {
    handle /api/ping {
        reverse_proxy 127.0.0.1:8765
    }
    # Keep your existing handlers / reverse_proxy here.
}
```

Caddy can provide HTTPS for the hostname when its DNS points to the Caddy host and ports 80/443 reach it. If the Minecraft server is in a separate container from the reverse proxy, configure the plugin's `bind-address` to `0.0.0.0`, expose the plugin port only to the proxy/private network, and firewall it from public access. CORS is not a security firewall.

Paper/Spigot configuration is created at `plugins/AscensionPlayerPing/config.yml`. Velocity configuration is created at `plugins/ascensionplayerping/config.properties`. Set `allowed-origin` to:

```
https://nasheyisthere.github.io
```

If you use a different HTTPS API hostname/path, update `PLAYER_PING_API` near the top of the script in `server-status/index.html` to that public HTTPS URL.

## Verify it

From the Minecraft server host, run:

```sh
curl http://127.0.0.1:8765/api/ping
```

You should receive JSON with `averagePingMs` and `sampleCount`. Then open the public HTTPS API route in a browser. Finally refresh the ASCENSION FFA status page. Its **Avg Player Ping** value polls every 5 seconds; the plugin refreshes its internal samples once per second.

If `sampleCount` is 0, no online player's ping is available yet. If the website shows `SETUP`, the public HTTPS route is not reachable or the plugin is not running.
