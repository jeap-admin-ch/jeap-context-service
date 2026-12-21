# Statusmodell

Jedes Gesuch hat genau einen Status. Dieses Dokument beschreibt die Status und welche Übergänge zwischen ihnen
erlaubt sind. Umgesetzt ist das Modell im Enum `GesuchStatus`; ein nicht erlaubter Übergang führt zu einer
`UnzulaessigerStatuswechselException` und wird nicht gespeichert.

## Status

| Status           | Bedeutung                                                        | Endstatus |
|------------------|------------------------------------------------------------------|-----------|
| `EINGEREICHT`    | Das Gesuch ist eingegangen und noch niemandem zugewiesen         | nein      |
| `IN_PRUEFUNG`    | Eine Sachbearbeiterin oder ein Sachbearbeiter prüft das Gesuch   | nein      |
| `RUECKFRAGE`     | Es fehlen Angaben; das Gesuch liegt bei den Gesuchstellenden     | nein      |
| `BEWILLIGT`      | Die positive Verfügung ist signiert und versandt                 | ja        |
| `ABGELEHNT`      | Die negative Verfügung ist signiert und versandt                 | ja        |
| `ZURUECKGEZOGEN` | Die Gesuchstellenden haben das Gesuch zurückgezogen oder es wurde abgeschrieben | ja |

Ein Entwurf im Portal hat noch keinen Status; ein Gesuch entsteht erst mit dem Einreichen.

## Erlaubte Übergänge

```
EINGEREICHT ──► IN_PRUEFUNG ──► BEWILLIGT
     │              │  ▲   └──► ABGELEHNT
     │              ▼  │
     │          RUECKFRAGE
     │              │
     └──────────────┴──────► ZURUECKGEZOGEN
```

| Von            | Nach             | Ausgelöst durch                                    |
|----------------|------------------|----------------------------------------------------|
| `EINGEREICHT`  | `IN_PRUEFUNG`    | Zuweisung an eine Person der Sachbearbeitung       |
| `EINGEREICHT`  | `ZURUECKGEZOGEN` | Rückzug durch die Gesuchstellenden                 |
| `IN_PRUEFUNG`  | `RUECKFRAGE`     | Sachbearbeitung stellt eine Rückfrage              |
| `IN_PRUEFUNG`  | `BEWILLIGT`      | Versand der positiven Verfügung                    |
| `IN_PRUEFUNG`  | `ABGELEHNT`      | Versand der negativen Verfügung                    |
| `IN_PRUEFUNG`  | `ZURUECKGEZOGEN` | Rückzug durch die Gesuchstellenden                 |
| `RUECKFRAGE`   | `IN_PRUEFUNG`    | Antwort der Gesuchstellenden im Portal             |
| `RUECKFRAGE`   | `ZURUECKGEZOGEN` | Rückzug oder Abschreibung nach unbeantworteter Rückfrage |

Alle anderen Kombinationen sind verboten. Insbesondere:

- **Kein direkter Entscheid aus `EINGEREICHT`.** Ein Gesuch muss zuerst jemandem zugewiesen sein, damit klar ist,
  wer es geprüft hat.
- **Kein Entscheid während einer Rückfrage.** Solange `RUECKFRAGE` gilt, wartet das Gesuch auf die
  Gesuchstellenden. Will die Sachbearbeitung trotzdem entscheiden, nimmt sie das Gesuch zuerst mit «Rückfrage
  beenden» zurück in die Prüfung.
- **Endstatus sind endgültig.** Ein bewilligtes, abgelehntes oder zurückgezogenes Gesuch lässt sich nicht wieder
  öffnen, auch nicht durch die Teamleitung.

## Warum Endstatus nicht geöffnet werden können

Ein Endstatus entspricht einer versandten Verfügung oder einem dokumentierten Rückzug. Würde das Gesuch wieder in
die Prüfung gehen, stünde der Status im Widerspruch zum versandten Dokument. Ist ein Entscheid falsch, erstellt die
Sachbearbeitung eine berichtigte Verfügung; der Status bleibt dabei gleich. Wollen die Gesuchstellenden ein
abgelehntes oder zurückgezogenes Vorhaben doch noch durchführen, reichen sie ein neues Gesuch ein. Im Portal
übernimmt «Als neues Gesuch einreichen» alle Angaben aus dem alten Gesuch und verweist auf dessen Nummer.

## Statushistorie

Jeder Übergang schreibt einen Eintrag in die Tabelle `gesuch_statushistorie`: alter und neuer Status, Zeitpunkt,
auslösende Person (oder `SYSTEM` bei automatischen Übergängen) und eine Begründung. Für `RUECKFRAGE`, `ABGELEHNT`
und `ZURUECKGEZOGEN` ist die Begründung Pflicht. Die Historie ist im Backoffice im Reiter «Verlauf» sichtbar und
wird nie geändert.

## Gleichzeitige Bearbeitung

Ändern zwei Personen gleichzeitig den Status desselben Gesuchs, gewinnt die erste. Die zweite erhält die Meldung
«Das Gesuch wurde in der Zwischenzeit geändert» und sieht den neuen Stand (optimistisches Locking über die Spalte
`version`).
