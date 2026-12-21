# Gebühren

Für jede Bewilligung erhebt die Stadt eine Gebühr. Grundlage ist der Gebührentarif zum Reglement über die Nutzung
des öffentlichen Grundes der Stadt Musterstadt. Die Beträge stehen in der Konfiguration
(`bewilligung.gebuehren.*`), damit eine Tarifänderung kein neues Release braucht. Berechnet wird die Gebühr in der
Klasse `GebuehrenRechner`, und zwar beim Entscheid: die Verfügung enthält die Gebühr mit allen Positionen.

## Bestandteile

Die Gebühr setzt sich aus drei Teilen zusammen:

| Position          | Berechnung                                                                   |
|-------------------|------------------------------------------------------------------------------|
| Grundgebühr       | CHF 80.00 pro Gesuch, unabhängig von Grösse und Dauer                        |
| Flächenzuschlag   | nach belegter Fläche und Anzahl Tage, gestaffelt (siehe unten)               |
| Dauerzuschlag     | CHF 25.00 pro Veranstaltungstag ab dem dritten Tag                           |

### Flächenzuschlag

Massgebend ist die belegte Fläche in Quadratmetern, wie sie der Perimeter im Gesuch ergibt.

| Fläche              | Zuschlag pro m² und Tag |
|---------------------|-------------------------|
| bis 50 m²           | kein Zuschlag           |
| 51 bis 500 m²       | CHF 0.90                |
| über 500 m²         | CHF 0.50 für den Anteil über 500 m² |

Die Staffel wirkt wie bei einem Stufentarif: Für 800 m² werden 450 m² zu CHF 0.90 und 300 m² zu CHF 0.50
berechnet; die ersten 50 m² sind frei.

### Tage

Gezählt werden die Kalendertage, an denen der öffentliche Grund belegt ist. Reine Auf- und Abbautage zählen beim
Flächenzuschlag halb, beim Dauerzuschlag gar nicht. Ein Wochenmarkt mit Verfügung pro Jahr wird nach der Anzahl
Markttage abgerechnet.

## Ermässigung für gemeinnützige Vereine

Gemeinnützige Vereine und Stiftungen erhalten 50 % Ermässigung auf den Flächen- und den Dauerzuschlag. Die
Grundgebühr wird immer voll verrechnet, weil sie den Aufwand der Prüfung deckt.

Voraussetzungen:

- Im Gesuch ist «gemeinnützige Organisation» angekreuzt.
- Die Statuten oder eine Bestätigung der Gemeinnützigkeit liegen als Beilage vor.
- Die Veranstaltung ist öffentlich und ohne Gewinnabsicht; Konsumationen zu üblichen Preisen sind erlaubt.

Die Sachbearbeitung bestätigt die Ermässigung im Backoffice. Ohne Bestätigung rechnet das System den vollen Tarif.
Quartiervereine, die einmal jährlich ein Fest durchführen, sind im Stammdatenregister als gemeinnützig hinterlegt
und müssen den Nachweis nicht jedes Jahr neu erbringen.

## Grenzen und Rundung

- Die Gebühr beträgt mindestens die Grundgebühr und höchstens CHF 12'000.00 pro Gesuch.
- Gerechnet wird intern mit `BigDecimal` auf vier Nachkommastellen.
- Erst das Total wird auf 5 Rappen gerundet, kaufmännisch: CHF 213.82 wird zu CHF 213.80, CHF 213.83 zu CHF 213.85.
  Die einzelnen Positionen werden nicht gerundet, damit sich Rundungsdifferenzen nicht aufsummieren.
- Es wird keine Mehrwertsteuer erhoben.

## Beispiel

Strassenfest eines gemeinnützigen Quartiervereins, 600 m², zwei Festtage und ein Aufbautag:

| Position                                      | Betrag     |
|-----------------------------------------------|------------|
| Grundgebühr                                   | 80.00      |
| Flächenzuschlag 450 m² × 0.90 × 2.5 Tage      | 1'012.50   |
| Flächenzuschlag 100 m² × 0.50 × 2.5 Tage      | 125.00     |
| Dauerzuschlag (unter drei Tagen)              | 0.00       |
| Ermässigung 50 % auf Zuschläge                | -568.75    |
| **Total**                                     | **648.75** |

Gerundet auf 5 Rappen ergibt das CHF 648.75.

## Änderungen am Tarif

Ein neuer Tarif gilt für Gesuche, die ab dem Stichtag eingereicht werden. Gesuche, die vorher eingereicht wurden,
werden nach dem alten Tarif berechnet. Die Konfiguration kennt dafür mehrere Tarifversionen mit `gueltigAb`.
