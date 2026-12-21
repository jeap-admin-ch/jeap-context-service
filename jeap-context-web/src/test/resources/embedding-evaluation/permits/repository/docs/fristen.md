# Fristen

Damit die Fachabteilung und die beteiligten Ämter genug Zeit für die Prüfung haben, gelten für Gesuche feste
Fristen. Dieses Dokument beschreibt, welche Fristen es gibt, wie sie berechnet werden und was das System bei
Fristablauf tut. Die Überwachung läuft im Job `FristenUeberwachung`, jeden Morgen um 05:30.

## Einreichefrist

Ein Gesuch muss **mindestens 30 Tage vor dem ersten Durchführungstag** eingereicht sein. Für Grossveranstaltungen mit
mehr als 1'000 erwarteten Personen gilt eine Frist von **90 Tagen**, weil Polizei und Sanität ihre Einsätze planen
müssen.

| Art der Veranstaltung                         | Einreichefrist |
|-----------------------------------------------|----------------|
| Informationsstand bis 10 m², ohne Infrastruktur | 10 Tage      |
| Übliche Veranstaltung                         | 30 Tage        |
| Grossveranstaltung über 1'000 Personen        | 90 Tage        |

Das Portal prüft die Frist beim Einreichen. Ist sie unterschritten, lässt sich das Gesuch nicht einreichen; die
Gesuchstellenden sehen das früheste mögliche Datum und den Hinweis, sich telefonisch bei der Fachabteilung zu
melden. In begründeten Ausnahmefällen, etwa bei einer kurzfristig verschobenen Veranstaltung, erfasst die
Sachbearbeitung das Gesuch selbst im Backoffice. Diese «verspäteten Gesuche» sind in der Arbeitsliste markiert, und
die Fachabteilung behandelt sie ohne Garantie auf einen rechtzeitigen Entscheid.

## Behandlungsfrist

Die Fachabteilung entscheidet spätestens **10 Tage vor dem ersten Durchführungstag**. Ist ein Gesuch 15 Tage vorher
noch nicht entschieden, erscheint es in der Arbeitsliste der Teamleitung als dringend.

## Frist für Rückfragen

Stellt die Sachbearbeitung eine Rückfrage, haben die Gesuchstellenden **10 Arbeitstage** Zeit zu antworten. Die
Sachbearbeitung kann die Frist einmal um 5 Arbeitstage verlängern, wenn die Gesuchstellenden darum bitten.

Arbeitstage sind Montag bis Freitag ohne die Feiertage der Stadt. Die Feiertage stehen in der Tabelle
`feiertag` und werden jedes Jahr im Dezember für das Folgejahr nachgeführt. Fehlen sie für das laufende Jahr,
meldet der Job einen Fehler und berechnet keine Fristen, statt falsch zu rechnen.

## Erinnerungen

Die Gesuchstellenden werden an eine offene Rückfrage erinnert:

1. nach **5 Arbeitstagen** ohne Antwort,
2. **2 Arbeitstage vor Ablauf** der Frist.

Jede Erinnerung wird nur einmal verschickt; der Job merkt sich in `rueckfrage.erinnerung_stufe`, welche bereits
versandt ist. Läuft der Job einmal nicht, holt er verpasste Erinnerungen am nächsten Morgen nach, aber nie mehr
als eine pro Gesuch und Tag. Wie die Erinnerungs-Mail aussieht, steht in [Benachrichtigungen](benachrichtigungen.md).

## Was bei Fristablauf passiert

| Frist abgelaufen      | Folge                                                                       |
|-----------------------|-----------------------------------------------------------------------------|
| Rückfrage unbeantwortet | Das Gesuch wird abgeschrieben (Status `ZURUECKGEZOGEN`, Begründung «Rückfrage nicht beantwortet») |
| Behandlungsfrist      | Keine automatische Folge; das Gesuch bleibt in der Prüfung, die Teamleitung wird informiert |
| Veranstaltung vorbei, Gesuch offen | Abschreibung am Tag nach dem letzten Durchführungstag          |

Vor einer Abschreibung wegen unbeantworteter Rückfrage gibt es eine Schonfrist von einem Arbeitstag: Antworten, die
am Ablauftag spät abends eintreffen, werden noch berücksichtigt. Die zuständige Sachbearbeiterin oder der
zuständige Sachbearbeiter erhält eine Mitteilung im Backoffice. Nach der Abschreibung bleibt den Gesuchstellenden
nur ein neues Gesuch, für das wieder die Einreichefrist gilt.

## Konfiguration

Alle Fristen stehen in `application.yml` unter `bewilligung.fristen`. Eine Änderung gilt für neue Gesuche und neue
Rückfragen; laufende Fristen werden nicht neu berechnet.
