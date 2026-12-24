# Blockphone

3D-Handy für Minecraft 26.2 mit Chat, Anrufen und Videoanrufen, serverweit und auch vom echten Smartphone.

| Teil | Datei | Wohin |
|---|---|---|
| Mod | `dist/blockphone-mod-0.1.0.jar` | bei jedem Spieler in `mods`, zusammen mit Fabric API |
| Plugin | `dist/blockphone-paper-0.1.0.jar` | auf dem Paper-Server in `plugins` |
| Web-App | `docs/` | GitHub Pages |

Tasten: **H** Handy öffnen, **J** annehmen, **N** ablehnen oder auflegen (änderbar unter Steuerung).

## 1. Nur im Spiel

Plugin auf den Server legen, neu starten, Mod installieren. Es ist kein weiterer Port nötig.

## 2. Mit Smartphone

**Web-App:** liegt fertig unter https://ademerci.github.io/blockphone/. Für eine eigene Kopie das Repository
forken und unter *Settings → Pages* „Deploy from a branch“, Branch `main`, Ordner `/docs` wählen.

**Adresse für den Server:** GitHub Pages liefert nur die Seite aus. Das Smartphone muss zusätzlich
deinen Paper-Server über `wss://` erreichen. Das Plugin lauscht dafür auf `127.0.0.1:8790`, davor
gehört eine verschlüsselte Verbindung:

- *Ausprobieren:* `cloudflared tunnel --url http://127.0.0.1:8790` auf dem Serverrechner. Kostenlos und
  ohne Konto, die Adresse ändert sich aber bei jedem Start.
- *Dauerhaft:* kostenloser Name bei DuckDNS, Ports 80 und 443 freigeben und Caddy mit dieser Datei:

      deinname.duckdns.org {
          reverse_proxy 127.0.0.1:8790
      }

Bei gemieteten Servern ohne eigenen Zugriff auf den Rechner geht beides meist nicht.

In `plugins/Blockphone/config.yml` eintragen und den Server neu starten:

    address: wss://deinname.duckdns.org

Dann im Spiel `/phone` eingeben und den Link auf dem Smartphone öffnen, oder Code und Adresse eintippen.

## Gut zu wissen

- Das Smartphone klingelt nur, solange die Seite offen ist.
- Nachrichten und Anruflisten liegen unverschlüsselt in `plugins/Blockphone/data.json`. Ton und Bild werden
  nicht gespeichert, laufen aber über den Server; der Betreiber könnte sie technisch mitlesen.
- Ein Videoanruf braucht je Richtung ungefähr 1 bis 3 Mbit/s auf der Leitung des Servers.

## Bauen und testen

    sh g.sh build                      # Java 25 und Gradle liegen in .tools
    sh g.sh :mod:runClientGameTest     # spielt alles in einem echten Minecraft durch
