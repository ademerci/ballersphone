# BallersPhone

3D-Handy für Minecraft 26.2 mit Chat, Anrufen, Videoanrufen und Gruppenanrufen (bis 8 Personen). Es funktioniert
auf jedem Minecraft-Server und vom echten Smartphone aus: Die Mod verbindet sich direkt mit einem Relay bei
Cloudflare. Auf dem Minecraft-Server muss nichts installiert sein.

![Selfie-Aufnahme für ein Reel, das Schwert bleibt in der Haupthand](bilder/spiel.png)

![Startseite, Chat, Videoanruf und Reels](bilder/handy.png)

## Installieren

1. [Mod herunterladen](https://github.com/ademerci/ballersphone/releases/latest) (die `.jar`-Datei) und zusammen mit der
   [Fabric API](https://modrinth.com/mod/fabric-api) in den `mods`-Ordner von Minecraft 26.2 mit Fabric legen.
2. In eine Welt oder auf einen Server gehen und **H** drücken.

| Teil | Ordner | Wo es läuft |
|---|---|---|
| Mod | `mod/` | bei jedem Spieler in `mods`, zusammen mit Fabric API |
| Relay | `relay/` | einmal bei Cloudflare, kostenloser Tarif genügt |
| Web-App | `docs/` | GitHub Pages: https://ademerci.github.io/ballersphone/ |

Tasten: **H** Handy öffnen, **J** annehmen, **N** ablehnen oder auflegen (änderbar unter Steuerung).

## Eigenes Relay einrichten (nicht nötig, eins ist schon eingetragen)

Du brauchst ein kostenloses Cloudflare-Konto und Node.js.

    cd relay
    npm install
    npx wrangler login
    npm run deploy

Am Ende steht eine Adresse wie `https://blockphone.deinname.workers.dev`. Trage sie mit `wss://` statt `https://` ein:

- in `mod/src/main/resources/ballersphone-relay.txt`, danach die Mod neu bauen
- in `docs/app.js` bei `RELAY`

Zum Ausprobieren ohne Neubau geht auch die Datei `config/ballersphone-relay.txt` im Minecraft-Ordner und in der Web-App
„Eigenes Relay“. Alle, die miteinander telefonieren, müssen dasselbe Relay nutzen.

## Benutzen

1. Handy öffnen, „Freunde“, Minecraft-Namen eingeben. Der andere muss die Mod schon einmal benutzt haben und die
   Anfrage annehmen.
2. „Telefon“: anrufen, oder oben rechts mehrere Freunde für einen Gruppenanruf auswählen. Im Gespräch holt
   „Dazuholen“ weitere dazu.
3. „Koppeln“ zeigt einen Code für die Web-App auf dem Smartphone.
4. „Reels“: mit + bis zu 15 Sekunden aufnehmen (das Handy darf dabei zu sein, **N** beendet) und posten. Deine Freunde
   sehen sie im Spiel und in der Web-App, können liken und kommentieren. Aufnehmen geht nur im Spiel. Jeder behält seine
   20 neuesten Reels.
5. „Mikrofon“: das Mikrofon für Anrufe und Reels auswählen, auch mitten im Gespräch.

## Gut zu wissen

- Man braucht einen gekauften Minecraft-Account. Das Relay prüft ihn über Mojangs Signaturen; das Zugangstoken
  verlässt den Rechner nie.
- Das Smartphone klingelt nur, solange die Seite offen ist.
- Kontakte, Nachrichten, Anruflisten und Reels liegen im Relay. Ton und Bild von Anrufen werden nicht gespeichert, laufen aber
  hindurch; wer das Relay betreibt, könnte sie technisch mitlesen.
- Cloudflares kostenloser Tarif erlaubt 100.000 Anfragen am Tag. Ist er aufgebraucht, geht es erst am nächsten Tag weiter.
- Tauscht Mojang seine Schlüssel aus, schlägt die Anmeldung fehl. Dann `relay/src/keys.js` erneuern und neu veröffentlichen.

## Bauen und testen

    sh g.sh build                      # Java 25 und Gradle liegen in .tools
    sh g.sh :mod:runClientGameTest     # spielt alles in einem echten Minecraft gegen das Relay durch
    cd relay && npm test               # Relay allein, in Cloudflares Laufzeit
