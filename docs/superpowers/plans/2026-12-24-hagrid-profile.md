# Konfigurierbare Radflotten und Mikrohubs in HAGRID

**Ziel** ist ein reproduzierbarer Vergleich mit der bisherigen Szenariodatei und jsprit 1.8.
[Modellentwurf und Literatur](../../../runs/hannover/bike/profile.md)

Die Dateiauflösung ordnet jeder Kette ihre Vorgaben zu. Der vorhandene
Weg von Zuteilung über jsprit und MATSim Freight bis QSim bleibt erhalten.
Keine globalen Fahrzeugänderungen oder zusätzliche Suchschleifen.

## Umsetzung und Prüfung

- [x] Profile und Beispiel. In `ScenarioFile` und `ScenarioFileLoader` Referenzen,
  Überschreibungen, Einheiten und den alten Pfad prüfen. Ungültige Referenzen
  und überlappende Auslastung vor dem Lauf erkennen.
- [x] Flotte. In `MicroHubPlanning` das gewählte Profil für die aktive Kette
  bereitstellen. Beispiel mit dem unergänzten Standardfuhrpark validieren.
- [x] Lasten und Zeiten. In Zuteilung, Servicebildung, Merge und
  `RoutingSolutions` Plätze und Nutzlast separat prüfen. Übergewicht,
  Servicezeit, Reserve und gemeinsame Hubkapazität im Test abdecken.
- [x] Kostenvergleich. Je Standort einmalige Fixkosten und Umschlag getrennt
  ausweisen. Inkompatible Nachfrage und unvollständige Varianten zurückweisen.
- [x] Netz. Geschwindigkeitsvorgaben pro Wegart, Belag und Steigung nur bei
  vorhandenen Angaben anwenden. Referenznetz ohne Vorgaben erhalten.
- [x] Endkontrolle. Altes und neues Szenario mit identischen Eingaben prüfen,
  Laufzeit und Spitzenarbeitssatz getrennt von fachlichen Änderungen ausweisen.
  Alle HAGRID- und Auswertungstests durchführen.

## Prüfung am 25. Dezember 2026

530 HAGRID-Tests und 161 Python-Tests mit 20 Untertests bestanden. Zwei Pakete
am selben Stopp mit zusammen 3 kg ergeben bei 2 kg Nutzlast im Test zwei
getrennte Touren. Ein weiterer Test prüft den Weg über XML bis QSim ohne
vorgegebenen Radtyp.

Die vier Varianten aus [hannover-profiles.json](../../../runs/hannover/bike/hannover-profiles.json)
bestanden die Eingabeprüfung mit den drei beispielhaften Geschwindigkeitsregeln,
362.864 klassifizierten Radlinks und dem Standardfuhrpark ohne `ct_cep_bike`.
Der erste Punkt für Mitte hatte keinen Radzugang in 50 m. Der neue Testpunkt
wurde ohne Lockerung der Grenzen geprüft.

| Standort | Straßenzugang | Radzugang |
| --- | --- | --- |
| Linden | `1717174` | `cb_139151589_1524991337_25529748` |
| Mitte | `299319-2362891` | `cb_23003883_10871616849_1528634814` |

### Kleiner durchgängiger Vergleich

Der Prüffall übernimmt aus dem [Netztest](../../../runs/hannover/bike/region-hannover.md)
das reale Radnetz mit 3 km Puffer um das Bediengebiet von Linden. Der Straßenring
und die drei Pakete sind synthetisch. Die Eingabeprüfung oben und der Tourentest
sind getrennte Prüfungen. Die Zeitmessungen verwenden das bisherige Netz ohne
zusätzliche Temporegeln, eine feste Quelle, White Label, ein Rad und einen
Zubringer je Welle. Java 21 mit 6 GiB Heap-Obergrenze, vier aktiven Prozessoren
in der JVM, zwei Routingthreads, jsprit 1.8 mit Seed 42 und acht Suchiterationen.
Gemessen wird der gesamte JVM-Prozess von Netzimport bis zum Ende der
QSim-Iterationen 24 bis 26. Der Speicherwert ist der höchste Windows-Arbeitssatz.

| Lauf | Zeit in s | CPU in s | Spitze in MiB | Touren | Rad in m | Straße in m |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 1 · XML-Referenz | 40,43 | 44,95 | 1.921,7 | 5 | 420,486 | 1.600 |
| 2 · Profil 40 | 61,58 | 61,25 | 1.877,9 | 5 | 420,486 | 1.600 |
| 3 · Zwei Wellen mit je einem Platz | 75,65 | 109,78 | 1.674,2 | 7 | 840,972 | 2.000 |
| 4 · Profil 40 | 80,42 | 73,61 | 1.946,3 | 5 | 420,486 | 1.600 |
| 5 · XML-Referenz | 41,06 | 48,61 | 1.877,3 | 5 | 420,486 | 1.600 |

Das Profil war in beiden Reihenfolgen langsamer. Die drei Simulationsiterationen
dauerten laut Log zusammen rund 29 und 35 s mit Profil gegenüber jeweils 11 s
in der Referenz. Die mittlere Gesamtauslastung des Rechners lag bei Lauf 4 bei
49,1 %, bei Lauf 5 bei 54,3 %. Das reicht nicht aus, um die Ursache zuzuordnen.
Dafür unterscheiden sich auch die Ansätze für Bedienung, Entladung, Fahrzeug
und Freigabe. Der Vergleich isoliert keinen einzelnen Parameter.

Ein zusätzliches Diagnosepaar mit Java Flight Recorder bleibt ausgeschlossen.
Die XML-Referenz brauchte dabei 92,16 s. Der Profillauf enthielt einen
Zeitsprung von 00:41 bis 08:03 Uhr. Beide Java-Prozesse hatten dieselben
acht logischen CPUs zur Verfügung. Die Prüfergebnisse zu Aufträgen, Touren,
Strecken, Bewertungen und Übergaben blieben je Konfiguration unverändert.

Die XML-Referenz reproduzierte Tourenzahlen, Strecken, Auftrags-IDs, Übergaben und
jsprit-Werte des früheren Prüflaufs. Alle Varianten bedienten dieselben drei
Pakete, davon zwei per Rad und eines regulär per Van. Die Radfahrten der beiden
Wellen starteten nach der Übergabe um 10:44:41 und 12:10:00 Uhr. Für den
Funktionstest war bewusst nur ein Paketplatz je Fahrt verfügbar. Dadurch
entstanden eine zweite Radfahrt und eine zusätzliche Zubringertour.
Die Tageskosten für ein Rad wurden in der Vergleichsrechnung nur einmal
mit 15 € berücksichtigt. Die Summe mit einem 40er-Rad betrug 106,08 €,
in der erzwungenen Kombination mit zwei Wellen 122,21 €. Das ist keine
Prognose für regionale Betriebskosten. Die XML-Referenz hat andere Kostensätze
und ist kein finanzieller Vergleichsmaßstab.

Die kleinen Läufe testen die durchgängige Funktion. Sie enthalten weder die
gesamte Nachfrage der Region noch eine lokale Validierung der Zeit- oder
Kostenannahmen. Ein Standortentscheid erfordert die geplante Nachfrage,
realistische Anlieferung, lokale Stoppzeiten, Kosten und verfügbare Flächen.
