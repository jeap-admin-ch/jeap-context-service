# Bewilligungsportal

Das Bewilligungsportal ist die Fachapplikation der Abteilung Bewilligungen öffentlicher Grund der Stadtverwaltung
Musterstadt. Veranstalterinnen und Veranstalter reichen damit online ein Gesuch für die Nutzung des öffentlichen
Grundes ein - für einen Wochenmarkt, ein Konzert im Stadtpark, ein Quartier- oder Strassenfest. Die
Sachbearbeitenden prüfen die Gesuche im Backoffice, stellen Rückfragen, verfügen Auflagen und entscheiden.

Das Portal ersetzt das Altsystem «Allmendo», in dem die Sachbearbeitung die per E-Mail oder Post eingegangenen
Gesuche bis jetzt von Hand erfasste.

## Module

| Modul                   | Inhalt                                                                      |
|-------------------------|-----------------------------------------------------------------------------|
| `bewilligung-portal`    | Angular-Frontend für Gesuchstellende (Online-Formular, Postfach)            |
| `bewilligung-backoffice`| Angular-Frontend für Sachbearbeitung und Teamleitung                       |
| `bewilligung-backend`   | Spring-Boot-Backend: Gesuche, Status, Gebühren, Fristen, Verfügungen, Events |
| `bewilligung-migration` | Einmalige Übernahme der Daten aus dem Altsystem                             |
| `bewilligung-e2e`       | End-to-End-Tests mit Playwright                                             |

Die Fachlogik liegt im Backend unter `src/main/java/ch/example/bewilligung/`, ein Package pro Fachbereich
(`gesuch`, `gebuehren`, `fristen`, `verfuegung`, ...).

## Lokaler Start

Voraussetzungen: Java 21, Node.js 20, Docker.

```bash
# Datenbank, Kafka und Mailpit starten
docker compose up -d

# Backend mit synthetischen Testdaten
./mvnw -pl bewilligung-backend spring-boot:run -Dspring-boot.run.profiles=lokal,testdaten

# Portal und Backoffice
cd bewilligung-portal && npm install && npm start
cd bewilligung-backoffice && npm install && npm start
```

Das Portal läuft dann auf `http://localhost:4200`, das Backoffice auf `http://localhost:4300`. Die lokalen
Benutzer und ihre Rollen sind in [docs/entwicklung.md](docs/entwicklung.md) beschrieben.

## Dokumentation

Fachlich:

- [Fachmodell](docs/fachmodell.md) - die Begriffe und wie sie zusammenhängen
- [Statusmodell](docs/statusmodell.md) - Status eines Gesuchs und erlaubte Übergänge
- [Gebühren](docs/gebuehren.md) - Berechnung der Gebühren
- [Fristen](docs/fristen.md) - Einreichefrist, Rückfragen, Erinnerungen
- [Berechtigungen](docs/berechtigungen.md) - Rollen, Vier-Augen-Prinzip, Stellvertretungen
- [Auflagen](docs/auflagen.md) - Auflagen einer Bewilligung und ihre Kontrolle
- [Verfügung](docs/verfuegung.md) - PDF, Rechtsmittelbelehrung, Signatur, Versand
- [Benachrichtigungen](docs/benachrichtigungen.md) - E-Mails an Gesuchstellende
- [Zahlungen](docs/zahlungen.md) - Rechnung, QR-Rechnung, Mahnwesen
- [Mehrsprachigkeit](docs/mehrsprachigkeit.md) - Deutsch, Französisch, Italienisch
- [Suche](docs/suche.md) - Suche im Backoffice
- [Barrierefreiheit](docs/barrierefreiheit.md) - das Online-Formular für alle

Technisch und Betrieb:

- [Architektur](docs/architektur.md) - Systemkontext, Komponenten, Entscheide
- [Schnittstellen](docs/schnittstellen.md) - Adressdienst, Geodienst, Kafka-Topics
- [Datenschutz](docs/datenschutz.md) - Personendaten, Aufbewahrung, Auskunft
- [Datenmigration](docs/datenmigration.md) - Übernahme aus dem Altsystem
- [Betrieb](docs/betrieb.md) - Monitoring, Alarme, Pikett, Runbook
- [Deployment](docs/deployment.md) - Pipeline, Umgebungen, Freigabe
- [Releases](docs/releases.md) - Planung, Versionierung, Release Notes, Hotfixes
- [Entwicklung](docs/entwicklung.md) - lokale Umgebung, Testdaten, Konventionen

## Kontakt

Team Allmend, Informatik der Stadtverwaltung Musterstadt. Fragen zur Fachlichkeit gehen an die Fachabteilung
Bewilligungen öffentlicher Grund, technische Fragen ins Teamboard.
