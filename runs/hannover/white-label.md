# White Label in Hannover

In [HAGRID2MATSimPipelineRunner](../../hagrid/simulation/src/main/java/hagrid/hannover/HAGRID2MATSimPipelineRunner.java) bestimmt `SCENARIOS` die Läufe. Für einen einzelnen Lauf den Inhalt des Arrays durch den gewünschten Eintrag ersetzen. Die vorhandene Versuchsreihe bleibt im Repository standardmäßig aktiv.

```java
private static final ScenarioConfig[] SCENARIOS = {
    settings("wl_anderten", LocalDate.of(2025, 5, 13), "160_l")
        .whiteLabel(true, "dhl", "hermes", "amazon")
        .transshipmentHub("dhl_hannover_anderten")
        .transshipmentCostPerParcel(0.125)
        .build()
};
```

Der Tag dient zur Unterscheidung der Ausgabeverzeichnisse. Pro Kombination aus Anbietern, Hub und Kosten einen eigenen Tag wählen. Der Tag fließt auch in den Zufallsstartwert ein. Die Eingangsmengen bleiben gleich, zufällig erzeugte Gewichte und Zustellversuche können zwischen Varianten abweichen.

| Einstellung im Builder | Wirkung |
|---|---|
| `.whiteLabel(false)` | Basisfall. Anbieter nutzen ihre eigenen Depots. Hinterlegte Teilnehmer, Umschlaghub und Kosten bleiben wirkungslos. |
| `.whiteLabel(true)` oder `.concepts("white_label")` | Alle sieben Paketdienste bündeln die letzte Meile. |
| `.whiteLabel(true, "dhl", "hermes")` | Nur DHL und Hermes fahren gemeinsam als `wl`. DP/DHL-Depots gehören zu DHL. |
| `.providerVehicleSizes("wl", "160_l")` | Eigene Fahrzeuggrößen für die gemeinsame Flotte. Ohne Angabe gelten die allgemeinen Größen. |
| `.transshipmentHub("dhl_hannover_anderten")` | Die gemeinsame Menge geht zuerst an diesen Hub. Von dort starten zusätzliche Lkw zu den anderen belieferten Depots der Gruppe. |
| `.transshipmentCostPerParcel(0.125)` | Beispielwert in EUR pro Paket bei der Übergabe an den gemeinsamen Betrieb. Ohne Angabe fallen 0 EUR an. |

Die verfügbaren Anbieter heißen `dhl`, `hermes`, `ups`, `amazon`, `dpd`, `gls` und `fedex`. Der Builder akzeptiert Groß- und Kleinschreibung. Die Methode `whiteLabel` wählt das Konzept für diesen Lauf. Für mehrere Varianten jeweils ein eigenes Element in `SCENARIOS` anlegen.

## Nachfrage und Depots

Der Lauf liest die B2B- und B2C-Felder des normalen Python-Exports. `wl_tag` dient, sofern vorhanden, zur Kontrolle der Gesamtmenge. Eine Datei mit ausschließlich `wl_tag` reicht zur Zuordnung der Anbieter und Kundengruppen nicht aus. Unter `input/hannover/demand` gilt für White Label die Reihenfolge `BASECASE_ddMMyyyy`, `calendar-yyyy-MM-dd`, `WHITE_LABEL_ddMMyyyy`. Abholpunkte kommen standardmäßig aus `stop_type`. Der gleiche Filter wie im Basisfall schließt Standorte mit mehr als 450 DHL-B2C-Paketen aus (Standardwert von `dhlBorder`).

Ein Umschlaghub muss ein bestehendes Depot eines teilnehmenden Anbieters in `input/hannover/hubs/KEP-hubs_v3.csv` sein. Seine ID entsteht aus Anbieter und Ort, etwa `dhl_hannover_anderten`, `hermes_langenhagen` oder `amazon_garbsen`. Ohne Umschlaghub erhalten die beteiligten Depots ihre Mengen direkt. DHL außerhalb der Gruppe behält seine übliche Versorgung über Anderten. Keine Variante benötigt eine Supply-XML aus einem anderen Lauf.

## Vorabend und Zustelltag

HAGRID simuliert einen wiederkehrenden Verkehrstag. In den Carrier-Dateien und den QSim-Ereignissen liegen die Fahrten auf derselben 24-Stunden-Uhr. Das Carrier-Attribut `serviceDayOffset` ordnet die Fahrten relativ zum Zustelltag ein. Eine Uhrzeit von 20 Uhr mit Versatz −1 liegt also zehn Stunden vor 06 Uhr des Zustelltags. Die Abendfahrten bleiben im simulierten Verkehr enthalten. Das Modell überträgt keinen realen Bestand zwischen zwei Kalendertagen.

| Stufe (`whiteLabelStage`) | Versatz | Zeitfenster |
|---|---:|---|
| `INBOUND` | −1 | Eingang ab 20 Uhr, Rückkehr bis Mitternacht. Gilt auch für die direkte Belieferung der Depots. |
| `TRANSFER` | 0 | Bei gewähltem Hub standardmäßig von 06:00 bis 07:45 Uhr. Das [Hannover-Beispiel](logistics-concepts.md) erlaubt den Start ab 05:30 Uhr und reserviert 30 Minuten für Verzögerungen. Die tatsächliche Rückkehr bleibt spätestens um 07:45 Uhr fällig. |
| `DELIVERY` | 0 | Bei gewähltem Hub frühestens 07:45 Uhr, auch für lokal zugestellte Pakete. Spätere Abfahrten und die Kundenzeitfenster bleiben erhalten. Ohne Hub gelten die normalen Zustellzeiten. |

Die Uhrzeit 07:45 ist eine gemeinsame Freigabe für die Zustellflotte. Auch wenn der erste Lkw bereits früher zurück ist, wartet die Flotte bis zu dieser Freigabe. Für den Weitertransport wählt HAGRID zwischen den Depots die schnellste Straßenverbindung nach den Geschwindigkeiten im Netz und der Lkw-Höchstgeschwindigkeit. Dadurch kann die Fahrstrecke länger werden. jsprit bewertet die gewählten Wege mit den Kosten der Flotte. Die Zustellung und die übrigen Anbieter behalten ihre gewohnte Routenwahl.

MATSim behält die geplanten White-Label-Zubringertouren inklusive ihrer Abfahrten bei der Neuplanung bei (`subpopulation=white_label_supply`). Verkehr und Stau wirken trotzdem auf die Fahrzeiten. Die Zustelltouren können weiterhin neu geplant werden. Je Iteration prüft HAGRID für die markierten Touren die in QSim beobachtete Abfahrt und Rückkehr. Bei fehlenden Ereignissen oder verletzten Zeitgrenzen meldet der Lauf die betroffene Tour und bricht ab.

## Mengen und Kosten prüfen

Der Szenariobericht nennt Teilnehmer, Hub, Satz, Paketmenge und Gesamtkosten. In der Zubringer-XML bezeichnet `supplyStage=inbound` die regionale Einfahrt und `supplyStage=transfer` die Weiterleitung vom Hub. Das Service-Attribut `destinationHub` nennt das Ziel. Pro Depot muss die eingehende Menge abzüglich weitergeleiteter Pakete der Zustellmenge entsprechen. Beim Addieren aller Fahrten zählt jede Weiterleitung als zusätzliche Transportleistung.

Der Preis gilt einmal je Paket beim Eintritt in den White-Label-Betrieb. Mit zentralem Hub umfasst das auch Pakete, die dort direkt in die Zustellung gehen. Ohne zentralen Hub erfolgt die Übergabe am jeweiligen Depot. Nur die eingehenden White-Label-Aufträge tragen `transshipmentCostEur`. Der Preis ist eine Auswertungsgröße. Er verändert die Zielfunktion von jsprit und die MATSim-Bewertung nicht.

Die erzeugte MATSim-Startdatei übernimmt Konzept, Datum und Tag. Die gewählten Depots und Zubringer stehen bereits in den Carrier-Plänen. Für den Beispieltag lautet die Lauf-ID `WHITE_LABEL_13052025_wl_anderten`.
