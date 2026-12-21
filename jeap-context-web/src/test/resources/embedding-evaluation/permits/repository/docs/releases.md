# Releases

Dieses Dokument beschreibt, wie das Team Allmend Releases plant, wie Versionen nummeriert werden, wie die Release
Notes für die Fachabteilung aussehen und wie wir mit Hotfixes umgehen. Wie eine Version technisch in die Umgebungen
kommt, steht in [Deployment](deployment.md).

## Releaseplanung

Wir liefern sechs ordentliche Releases pro Jahr, ungefähr alle zwei Monate. Die Termine legen wir im Dezember für das
ganze Folgejahr fest und stimmen sie mit der Fachabteilung ab:

| Release | Inhalt-Stopp   | Abnahme      | Produktion   |
|---------|----------------|--------------|--------------|
| 1       | Mitte Januar   | Ende Januar  | Anfang Februar |
| 2       | Mitte März     | Ende März    | Anfang April |
| 3       | Anfang Mai     | Mitte Mai    | Ende Mai     |
| 4       | Mitte Juli     | Ende Juli    | Anfang August |
| 5       | Mitte September| Ende September | Anfang Oktober |
| 6       | Mitte November | Ende November | Anfang Dezember |

- Zwischen Juni und August liefern wir nur Release 4, und nur mit kleinen Änderungen. In der Hauptsaison arbeitet
  die Fachabteilung am Anschlag und hat keine Zeit für Schulungen.
- Was zum Inhalt-Stopp nicht fertig ist, kommt ins nächste Release. Wir verschieben kein Release, um ein Feature
  noch hineinzunehmen.
- Grössere fachliche Änderungen, etwa ein neuer Gebührentarif, planen wir auf Release 6 oder 1, damit sie zum
  Jahreswechsel bereit sind.

Die Planung ist im Teamboard als Meilensteine sichtbar. Der Product Owner priorisiert die Tickets für das nächste
Release im Review mit der Fachabteilung.

## Versionierung

Die Version hat das Format `JJJJ.R.P`:

- `JJJJ` ist das Jahr,
- `R` die Nummer des ordentlichen Releases in diesem Jahr (1 bis 6),
- `P` die Patch-Nummer, 0 für das ordentliche Release, 1, 2, ... für Hotfixes.

Beispiel: `2027.3.0` ist das dritte Release 2027, `2027.3.1` der erste Hotfix dazu. Portal, Backoffice und Backend
tragen immer dieselbe Version, auch wenn sich eine Komponente nicht geändert hat. Die Version steht in der
Fusszeile des Backoffice, damit die Sachbearbeitung bei Fehlermeldungen angeben kann, mit welcher Version sie
arbeitet.

## Release Notes für die Fachabteilung

Zu jedem Release schreibt der Product Owner Release Notes für die Fachabteilung. Sie sind für Sachbearbeitende
geschrieben, nicht für Entwickler: keine Ticketnummern im Fliesstext, keine Fachbegriffe der Informatik, dafür
Bildschirmfotos.

Aufbau:

1. **Das Wichtigste in Kürze** - höchstens drei Sätze.
2. **Neu** - neue Funktionen, mit einem Satz, wozu sie dienen.
3. **Geändert** - was anders funktioniert als bisher, und was die Sachbearbeitung anders machen muss.
4. **Behoben** - Fehler, die gemeldet wurden, in der Sprache der Meldung.
5. **Für Gesuchstellende sichtbar** - was sich im Portal ändert, damit die Fachabteilung Anfragen am Telefon
   beantworten kann.

Die Release Notes erscheinen eine Woche vor der Produktion auf der Startseite des Backoffice. Bei grösseren
Änderungen gibt es zusätzlich eine halbstündige Vorführung auf der Abnahme. Die technischen Änderungen stehen
getrennt davon im `CHANGELOG.md`.

## Hotfixes

Ein Hotfix ist eine dringende Korrektur ausserhalb der Releaseplanung. Wir machen einen Hotfix nur, wenn ein Fehler
die Bearbeitung von Gesuchen verhindert, falsche Gebühren oder Fristen erzeugt oder Personendaten gefährdet. Alles
andere wartet auf das nächste Release.

- Der Hotfix-Branch `hotfix/2027.3.1` entsteht aus dem Tag der Version in Produktion, nicht aus `main`.
- Er enthält nur die Korrektur, keine weiteren Änderungen.
- Nach dem Hotfix wird die Korrektur auch nach `main` übernommen, damit sie im nächsten Release nicht fehlt.
- Die Release Notes eines Hotfix bestehen nur aus dem Abschnitt «Behoben».
