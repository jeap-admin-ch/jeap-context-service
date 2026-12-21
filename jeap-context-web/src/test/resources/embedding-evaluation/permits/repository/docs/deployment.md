# Deployment

Dieses Dokument beschreibt die Deployment-Pipeline des Bewilligungsportals, die Umgebungen und wie eine Version für
die Produktion freigegeben wird. Wie Versionen geplant und benannt werden, steht in [Releases](releases.md).

## Pipeline

Die Pipeline ist in `.pipeline/bewilligungsportal.yml` definiert und läuft auf der CI-Plattform der Stadt
(`ci.example.ch`). Jeder Push auf einen Branch startet die ersten Stufen; Deployments gibt es nur ab `main` und ab
Release-Tags.

| Stufe              | Inhalt                                                             | Branches       |
|--------------------|--------------------------------------------------------------------|----------------|
| Build              | Maven-Build des Backends, `npm ci` und Build der Frontends          | alle           |
| Tests              | Unit-Tests, Integrationstests mit Testcontainers                   | alle           |
| Qualität           | statische Analyse, Prüfung der Abhängigkeiten auf Schwachstellen   | alle           |
| Image              | Container-Images bauen und in `registry.example.ch` ablegen        | `main`, Tags   |
| Deploy ENTW        | automatisch                                                        | `main`         |
| Deploy TEST        | automatisch, jede Nacht um 02.00 der letzte Stand von `main`       | `main`         |
| E2E-Tests          | Playwright-Tests gegen TEST                                        | `main`         |
| Deploy ABN         | manuell ausgelöst                                                  | Release-Tags   |
| Deploy PROD        | manuell, nur nach Freigabe                                         | Release-Tags   |

Das Image wird nur einmal gebaut und unverändert durch alle Umgebungen geschoben. Was in der Abnahme getestet wurde,
ist also genau das, was in die Produktion geht. Die Konfiguration pro Umgebung kommt aus dem
Konfigurationsrepository `bewilligungsportal-config`, nicht aus dem Image.

## Umgebungen

| Umgebung     | Adresse                                  | Daten                                   | Zweck                          |
|--------------|------------------------------------------|-----------------------------------------|--------------------------------|
| Entwicklung  | `entw.bewilligungen.example.ch`          | synthetische Testdaten, täglich neu     | Entwicklung, schnelles Feedback |
| Test         | `test.bewilligungen.example.ch`          | synthetische Testdaten                  | E2E-Tests, Tests des Teams     |
| Abnahme      | `abn.bewilligungen.example.ch`           | anonymisierte Kopie der Produktion      | Abnahmetests der Fachabteilung |
| Produktion   | `bewilligungen.example.ch`               | echte Daten                             | Betrieb                        |

Auf Entwicklung und Test sind die Umsysteme durch Simulatoren ersetzt, ausser dem Geodienst, der eine eigene
Testinstanz hat. Auf der Abnahme sind die Abnahme-Instanzen der Umsysteme angeschlossen; E-Mails gehen dort nur an
Adressen der Domäne `example.ch`, alle anderen werden abgefangen.

## Freigabe für die Produktion

Eine Version kommt nur in die Produktion, wenn alle drei Punkte erfüllt sind:

1. **Abnahmetest bestanden**: Die Fachabteilung hat die Testfälle der Version auf der Abnahme durchgeführt und im
   Testprotokoll unterschrieben. Offene Fehler der Kategorie «hoch» gibt es keine.
2. **Change bewilligt**: Der Product Owner hat den Change im Change-Tool der Informatik eröffnet, und das
   Change-Board hat ihn bewilligt. Der Change nennt Version, Zeitfenster und Rollback-Plan.
3. **Zeitfenster**: Produktions-Deployments finden am Dienstag oder Donnerstag zwischen 18.00 und 20.00 Uhr statt.
   In der Hauptsaison gibt es am Freitag und vor Feiertagen keine Deployments.

Erst wenn der Change auf «bewilligt» steht, lässt die Pipeline die Stufe «Deploy PROD» zu; sie prüft die
Change-Nummer über die Schnittstelle des Change-Tools.

## Ablauf eines Produktions-Deployments

1. Die Person mit der Deployment-Rolle löst «Deploy PROD» mit der Change-Nummer aus.
2. Die Datenbankmigrationen laufen beim Start des neuen Backends.
3. Das Backend wird mit Rolling Update ersetzt; das Portal bleibt erreichbar.
4. Die Smoke-Tests der Pipeline prüfen Anmeldung, Formular und Backoffice.
5. Die Person schliesst den Change mit dem Resultat ab.

## Rollback

Schlagen die Smoke-Tests fehl, stellt die Pipeline das vorherige Image wieder her. Datenbankmigrationen schreiben
wir deshalb immer so, dass auch die vorherige Version mit dem neuen Schema läuft; Spalten werden erst im
übernächsten Release entfernt.
