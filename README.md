<p align="center"><img src="docs/icon.png" width="160" alt="RocketStart" style="image-rendering: pixelated"></p>

# RocketStart

RocketStart ist eine clientseitige Fabric-Mod für einen schnelleren Minecraft-Start bis zum bedienbaren Hauptmenü.

Unterstützt werden Minecraft 1.21.11, 26.1.x, 26.2 und 26.3. Pro Versionslinie gibt es eine eigene JAR.

## Was RocketStart ändert

- RocketStart überspringt den Probe-Absturzbericht beim Start. Der Notfallspeicher und die Erstellung echter Absturzberichte bleiben aktiv.
- Während des Block-Bootstraps werden identische Formvergleiche für Blockstützen einmal berechnet. Cache-Treffer kommen ohne erneuten Aufruf des Formvergleichs aus. Der Zwischenspeicher wird danach freigegeben.
- Minecraft wartet beim Start auf die Vorberechnung von Regeln zur Migration alter Weltdaten. RocketStart startet diese Vorberechnung im Hintergrund, sobald das Hauptmenü drei Sekunden lang offen war. Minecrafts eigentliche Migration bleibt aktiv. Beim sofortigen Öffnen einer alten Welt kann die Vorberechnung daher teilweise erst bei Bedarf anfallen.
- Beim ersten Ressourcen-Reload verteilt RocketStart die Sprites großer Texturatlanten auf weniger Hintergrundaufgaben. Die Reihenfolge der Sprite-Ergebnisse bleibt erhalten. Für einen Kompatibilitätstest kann diese Änderung mit `-Drocketstart.legacyAtlasLoading=true` separat abgeschaltet werden.
- Der Übergang vom erfolgreich geladenen Startbildschirm zum Hauptmenü dauert etwa eine Viertelsekunde. Andere Ladebildschirme und Ersteinrichtungsdialoge laufen wie gewohnt.
- **Launchpad** speichert die Zuordnung des Vanilla-Asset-Index in `rocketstart/launchpad/`. Der erste Start verwendet Minecrafts originalen Index. Spätere Starts können die binäre Zuordnung verwenden, solange die SHA-256-Prüfsumme des Originalindex stimmt. Ein ungültiger Cache führt zum normalen Ladepfad. Der Ordner kann bei geschlossenem Spiel gelöscht werden.
- **Klassen-Kühlhaus** speichert die von Mixin transformierten Klassen in `rocketstart/classcache/`. Der erste Start nimmt auf. Spätere Starts laden diese Klassen ohne erneute Mixin-Transformation und laden sie zusätzlich auf mehreren Threads vor. Geprüft werden Modliste, Inhalte der Mod-Jars, Mixin-Version, Roh-Bytes jeder Klasse und die Zuordnung der Mixins zu jeder Klasse. Klassen, deren Mixin-Plugins beim Anwenden eigene Logik ausführen, werden nie gecacht. Eine Mixin-Erweiterung mit unbekannter Anwende-Logik schaltet das Kühlhaus für den Start ab. Die Erweiterung von Manningham Mills (Fabric-ASM 2.3, z. B. in Farmer's Delight Refabricated) ist geprüft: Klassen, für die sie einen Ersatz-Transformer kennt, werden immer live transformiert, alles andere wird gecacht. Andere Versionen dieser Erweiterung schalten das Kühlhaus weiterhin ab. Erreicht ein Start mit Cache das Hauptmenü nicht, verwirft der nächste Start den Cache und nimmt neu auf. Crash-Berichte nennen für Klassen aus dem Cache keine angewendeten Mixins.
- **Polymer-Ressourcensuche**: resource-locator-api (in Polymer Patch Bundle) sammelt beim Start alle Dateien aller Mod-Ressourcenpakete in einer Menge, die bei jedem Eintrag alle bisherigen durchsucht. In großen Packs dauert das über eine Minute. RocketStart sammelt dieselben Einträge in derselben Reihenfolge mit einer Hash-Menge. Abschalten mit `-Drocketstart.resourceLocatorFix=false`.
- Die Formen-Caches aller Vanilla-Blockzustände werden nach dem Block-Bootstrap parallel berechnet. Mod-Blöcke rechnet weiterhin der Haupt-Thread. Erkennt RocketStart einen unbekannten Mod-Eingriff in diese Berechnung, rechnet es alles seriell. Die Deduplizierung von FerriteCore wird in Originalreihenfolge auf dem Haupt-Thread nachgeholt.
- **Späte Block-Caches**: Fabric API berechnet die Formen-Caches von Mod-Blöcken sofort bei der Registrierung auf dem Haupt-Thread. In Packs mit vielen Wand-, Treppen- und Stufenvarianten kostet das Minuten. RocketStart lässt diese Caches für Blöcke mit Vanilla-Klassen auf Hintergrund-Threads bauen, während die Mods weiter initialisieren. Bis ein Cache fertig ist, rechnet Minecraft die Werte live, wie bei Blöcken mit dynamischer Form. Blöcke mit eigener Mod-Klasse baut ein einzelner Hintergrund-Thread erst nach allen Mod-Entrypoints, nacheinander und während des Ressourcen-Reloads. So laufen nie zwei Formberechnungen einer Mod gleichzeitig. Vor dem Betreten einer Welt wartet RocketStart, bis alle fertig sind.
- **Formen-Archiv**: Die teuren Ergebnisse dieser Caches (Kollisionsform, Tragfähigkeit der Seiten, voller Block) speichert RocketStart für alle Blöcke mit Vanilla-Klassen in `rocketstart/blockshapes/`. Spätere Starts beantworten diese Berechnungen aus dem Archiv. Der Cache-Konstruktor läuft trotzdem, damit Mixins anderer Mods darin erhalten bleiben. Das Archiv gilt nur für dieselbe Modliste mit denselben Jar-Dateien. Nach dem Hauptmenü rechnet ein Hintergrund-Thread jeden 50. Block-Zustand live nach. Bei einer Abweichung wird das Archiv gelöscht und alle Formen werden sofort live neu berechnet.
- Bekannte Netzwerkaufrufe ohne Ergebnis, auf das jemand wartet, laufen vor dem Hauptmenü im Hintergrund: die Telemetrie von Anvian's Lib und die Update-Prüfung von Euphoria Patcher.
- **Menü zuerst**: Beim ersten Ressourcen-Reload wartet der Ladebildschirm nur auf das, was das Hauptmenü braucht. Block- und Item-Modelle, Entity-Renderer, Partikel und die Mod-Listener danach laden im Hintergrund weiter. Welt betreten, Server-Verbindungen, Ressourcenpaket-Wechsel und Mod-Bildschirme warten bei Bedarf hinter einem Ladebildschirm auf diesen Rest. Fragt ein Mod Modelle zu früh ab, schaltet sich die Funktion ab dem nächsten Start ab (`rocketstart/menu-first.disabled`). Die Apply-Schritte dieses Hintergrundteils beginnen erst, wenn der Start-Ladebildschirm ausgeblendet ist (höchstens drei Sekunden Aufschub), damit lange Einzelschritte wie der Aufbau aller Entity-Renderer das Ausblenden nicht anhalten.
- **Continuity-Atlas-Sperre**: Continuity ergänzt jeden Texturatlas um die Sprites seiner CTM-Dateien. Dafür wartet die erste Ladeaufgabe jedes Atlas auf einem Worker-Thread, bis Continuity die CTM-Dateien gelesen hat. Weil alle Atlanten gleichzeitig starten, können sie alle Worker von Minecraft belegen, und das Lesen der CTM-Dateien läuft dann auf einem einzigen Ersatz-Thread hinter allen anderen Ladeaufgaben. RocketStart reiht diese Atlas-Aufgaben erst ein, wenn Continuitys Ergebnis vorliegt. Aufgabe, Ergebnis und Reihenfolge der Sprites bleiben gleich. Ohne Continuity oder bei einer unbekannten Continuity-Version ändert sich nichts.
- Die CPU-Bezeichnung, die Minecraft beim Erstellen des Grafikgeräts über OSHI abfragt (`GLX._getCpuInfo`, Minecraft 1.21.11 bis 26.2), ermittelt RocketStart während des Vanilla-Bootstraps auf einem Hintergrund-Thread mit der Originalmethode. Alle Aufrufer erhalten diesen Wert. Ein zu früher Aufruf wartet darauf.
- **Schneller Atlas-Upload**: Minecraft lädt jedes Sprite eines Texturatlas einzeln in eine eigene kleine Textur und zeichnet es von dort in den Atlas, für jede Mip-Ebene. In großen Packs mit zehntausenden Sprites kostet das auf dem Haupt-Thread mehrere Sekunden. RocketStart setzt dieselben Texel samt Randstreifen auf der CPU in Zeilenbändern zusammen und lädt jedes Band mit einem Aufruf hoch. Sprites mit eigener Upload-Logik (z. B. von Fusion), fremde Mixins in diesem Ablauf und ersetzte Blit-Shader aus Ressourcenpaketen laufen weiter über Minecraft. Nach einem Fehler lädt Minecraft den Atlas normal.
- Am Ende des Start-Reloads springt der Ladebalken auf 100 %. Mods wie Remove Reloading Screen, die den Balken über dem Hauptmenü weiter anzeigen, warten sonst, bis er sich in kleinen Schritten pro Bild dem Ende genähert hat.
- Mipmap-Ketten der Texturatlanten und die eingelesene Unifont werden in `rocketstart/resourcecache/` gespeichert. Die Schlüssel bestehen aus Pixel- bzw. Dateiinhalten, Modliste und Formatversion.
- Die Patreon- und Versionsprüfungen von Xaero's Minimap und World Map laufen im Hintergrund statt auf dem Haupt-Thread. Netzwerkzugriffe des Haupt-Threads vor dem Hauptmenü werden mit Host und Aufrufer im Log gemeldet.
- Nach dem Hauptmenü schreibt RocketStart einen **Startbericht** nach `rocketstart/report.json`. Unter `rocketstart/reports/` liegen die zehn letzten Berichte. Er enthält Phasenzeiten, System- und JVM-Daten sowie die Statistiken aller Funktionen. Für Fehlersuche auf anderen Rechnern genügt diese Datei.

Die Wirkung hängt von Hardware, Mods und Grafik-Backend ab. RocketStart arbeitet im Minecraft-Prozess. Launcher-Downloads und Java-Start vor dem Einstieg der Mod liegen außerhalb dieses Pfads. Die Mod braucht weder Fabric API noch Fabric Language Kotlin.

## JVM-Startcache für Minecraft 26.x mit Java 25

Mit einem AOT-Cache kann Java bereits geladene und verknüpfte Klassen eines Startlaufs wiederverwenden. Der Cache gehört zu einer Instanz und wird auf dem jeweiligen Rechner erzeugt. Verwende für die beiden Schritte dieselbe Java-Installation und dieselben Mods. [Java-25-Dokumentation zum AOT-Cache](https://docs.oracle.com/en/java/javase/25/docs/specs/man/java.html#extra-options-for-java)

1. Installiere die passende RocketStart-JAR. Hänge in Vibe Launcher unter **Instanz-Einstellungen → Java & Leistung → JVM-Argumente** das Argument `-XX:AOTCacheOutput="C:/Pfad/zur/Instanz/minecraft/launchpad.aot"` an. Ersetze den Beispielpfad durch einen absoluten Pfad in deinem vorhandenen Minecraft-Ordner.
2. Starte die Instanz, warte auf das bedienbare Hauptmenü und beende Minecraft dort normal. Java schreibt die Datei beim Beenden. Warte, bis der Launcher die Sitzung wieder als beendet anzeigt.
3. Sobald `launchpad.aot` geschrieben ist, ersetze das Trainingsargument durch `-XX:+UnlockDiagnosticVMOptions -XX:-AOTReplayTraining -XX:AOTMode=auto -XX:AOTCache="C:/Pfad/zur/Instanz/minecraft/launchpad.aot"`. Java nutzt den Klassencache beim nächsten Start und kann bei einem inkompatiblen Cache regulär laden.

`-XX:-AOTReplayTraining` lässt Java seine JIT-Profile regulär erstellen. Bei der Wiedergabe gespeicherter Profile trat mit der Microsoft-Runtime 25.0.1 ein JVM-Absturz auf. Die Aufnahme kann je nach Instanz einige Minuten dauern. Wiederhole sie nach Änderungen an Java, Minecraft, Fabric Loader oder der Modliste. Mit dem zusätzlichen Argument `-Xlog:aot=info` zeigt die Zeile `Using AOT-linked classes: true` im Launcher-Log, dass Java den Klassencache nutzt. Entferne zum Abschalten die in Schritt 3 hinzugefügten Argumente. Minecraft 1.21.11 kann die RocketStart-JAR mit Java 21 verwenden.

## Countdown: Vorstart durch den Launcher

Mit Countdown kann ein Launcher eine Instanz schon vor dem Klick auf „Spielen“ starten. Java, Fabric Loader, Mixin und der Vanilla-Bootstrap laufen dann im Hintergrund. Danach hält die Instanz vor dem Fenster an. Minecraft hat zu diesem Zeitpunkt noch keine Sitzungsdaten gelesen. Beim Startsignal übernimmt Minecraft die echten Spielargumente und öffnet sofort sein Fenster.

Countdown ist nur aktiv, wenn Java mit `-Drocketstart.standby=<Pfad zur Handshake-Datei>` startet. Ohne dieses Argument ändert sich nichts.

### Ablauf für den Launcher

1. Prüfe, ob eine RocketStart-JAR mit Countdown im `mods`-Ordner liegt. Ohne RocketStart würde die Instanz sichtbar mit den Platzhaltern starten.
2. Starte die Instanz mit den üblichen JVM-Argumenten und zusätzlich `-Drocketstart.standby=<datei>`. Empfohlen ist außerdem `-Drocketstart.standbyParentPid=<PID des Launchers>`. Als Spielargumente genügen Platzhalter für die Sitzung. `--gameDir` und `--version` müssen bereits die echten Werte haben.
3. Nach dem Fabric-Loader-Lauf erscheint die Handshake-Datei. Sie gehört nur dem angemeldeten Benutzer und wird atomar ersetzt:
   `{"protocol":1,"pid":1234,"phase":"loading","port":50123,"token":"…"}`
   Sobald der Bootstrap fertig ist, wechselt `phase` auf `ready`.
4. Verbinde dich mit `127.0.0.1:<port>`. Jede Anfrage ist eine JSON-Zeile in UTF-8 mit `\n` am Ende und enthält das Token. Die Antwort ist ebenfalls eine JSON-Zeile.
5. Beim Klick auf „Spielen“ sende `{"token":"…","action":"go","args":["--username","…","--uuid","…","--accessToken","…","--userType","msa", …]}`. `args` sind dieselben Spielargumente wie bei einem normalen Start. Ein Startsignal während `loading` ist erlaubt. Die Antwort kommt dann, sobald die Instanz bereit ist. Bei Erfolg lautet sie `{"ok":true,"phase":"started","waitedMs":…}`, und das Fenster öffnet sich.

| Aktion | Wirkung |
|---|---|
| `status` | Liefert `phase` (`loading`, `ready`, `started`), `pid`, `uptimeMs` und `readyAfterMs`. |
| `go` | Startet das Spiel mit `args`. Mit `"mode":"merge"` ersetzt `args` nur die genannten Optionen. Alle übrigen Optionen bleiben wie beim Vorstart. Standard ist `"mode":"replace"`. |
| `abort` | Beendet die wartende Instanz mit Exit-Code 0. |
| `attach` | Hält die Verbindung offen. Bricht sie vor dem Start ab, beendet sich die Instanz. |

Ein abgelehntes Startsignal liefert `{"ok":false,"error":"…","detail":"…"}`. Die Instanz wartet danach weiter. `invalid_args` nennt die betroffenen Optionen. `mismatch` bedeutet, dass `gameDir` oder `version` vom Vorstart abweichen. Beende die Instanz dann mit `abort` und starte normal. Weitere Codes sind `unauthorized`, `bad_request`, `unknown_action` und `already_started`.

Die wartende Instanz beendet sich mit Exit-Code 0 nach `abort`, wenn der Launcher-Prozess endet oder nach `-Drocketstart.standbyTimeoutMinutes` (Standard 30). Exit-Code 75 bedeutet, dass der Standby nicht verfügbar ist, zum Beispiel weil RocketStart mit `-Drocketstart.countdown=false` oder `-Drocketstart.disabled=true` abgeschaltet ist. Die Handshake-Datei enthält dann `"phase":"disabled"` oder `"phase":"failed"`. Starte in diesen Fällen normal. Das gilt auch, wenn die Datei nicht erscheint. Beendest du den Prozess selbst, lösche danach die Handshake-Datei. Unter Windows sollte der Launcher vor dem Startsignal `AllowSetForegroundWindow(<pid>)` aufrufen, damit das Fenster im Vordergrund erscheint.

Wärme die Instanz neu vor, wenn sich Mods, Mod-Konfigurationen, Java, JVM-Argumente, Fabric Loader, Minecraft-Version oder Spielordner ändern. Starte keinen Vorstart, solange dieselbe Instanz läuft. Eine wartende Instanz belegt Arbeitsspeicher wie ein Spiel kurz vor dem Fenster. Die Zeile `Hauptmenü bereit nach X ms ab Startsignal` misst die Zeit vom Klick bis zum bedienbaren Menü. `src/test/java/dev/henny/rocketstart/countdown/StandbyClientTool.java` ist ein kleines Testwerkzeug für den Ablauf (`wait`, `go`, `launch`).

## Hänger-Sonde (Diagnose)

Liegt die Datei `rocketstart/probe.properties` im Spielordner, misst RocketStart jeden Frame-Hänger über 200 ms und sammelt dabei Stack-Proben des Render-Threads. Jeder Hänger über 1 s wird geloggt und sofort in `rocketstart/probe-report.json` geschrieben. Optional, jeweils einmalig: `autojoin=<server>` tritt einem Server bei, `autoworld=<Weltordner>` öffnet eine Einzelspielerwelt, `autoscreen=packs` öffnet den Ressourcenpaket-Bildschirm; `leaveAfterMs` (Standard 3000) bestimmt die Verweildauer, `quitAfter=true` beendet danach das Spiel. Ohne die Datei ist die Sonde vollständig aus.

## Schalter

Jede Funktion lässt sich einzeln mit einem JVM-Argument abschalten: `-Drocketstart.classCache=false`, `-Drocketstart.prefetch=false`, `-Drocketstart.classCache.mmExtension=false` (Kühlhaus mit Manningham Mills wieder abschalten), `-Drocketstart.parallelBlockCaches=false`, `-Drocketstart.lateBlockCaches=false`, `-Drocketstart.lateBlockCaches.modClasses=false`, `-Drocketstart.shapeArchive=false`, `-Drocketstart.backgroundNetwork=false`, `-Drocketstart.menuFirst=false`, `-Drocketstart.applyAfterMenu=false`, `-Drocketstart.continuityGate=false`, `-Drocketstart.cpuInfoPrefetch=false`, `-Drocketstart.atlasCache=false`, `-Drocketstart.fastAtlasUpload=false`, `-Drocketstart.progressSnap=false`, `-Drocketstart.fontCache=false`, `-Drocketstart.xaeroAsync=false`, `-Drocketstart.networkGuard=false`, `-Drocketstart.resourceLocatorFix=false`, `-Drocketstart.report=false` und `-Drocketstart.countdown=false`. `-Drocketstart.disabled=true` schaltet alles ab. Die Ordner unter `rocketstart/` können bei geschlossenem Spiel gelöscht werden.

## Bauen

`gradlew.bat test buildAndCollect` erzeugt die installierbaren JARs unter `build/libs/0.2.4/`. Lege die passende JAR in den `mods`-Ordner des Fabric-Clients.

Mit `-Drocketstart.legacyBootstrap=true` lässt sich der bisherige Bootstrap-Pfad separat wiederherstellen. Für einen kontrollierten Startvergleich schaltet `-Drocketstart.disabled=true` die Optimierungen aus. `-Drocketstart.benchmark=true` beendet einen Testclient nach dem Hauptmenü und dem Schreiben von Launchpad-, Ressourcen-Cache und Startbericht. Die Zeile `Hauptmenü bereit` im Log misst die JVM-Laufzeit bis zum bedienbaren Menü.
