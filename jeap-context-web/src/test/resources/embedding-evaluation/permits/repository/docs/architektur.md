# Architektur

Dieses Dokument beschreibt den Systemkontext des Bewilligungsportals, seine Komponenten und die Architekturentscheide,
die das Team bisher getroffen hat. Details zu den einzelnen Umsystemen stehen in [Schnittstellen](schnittstellen.md).

## Systemkontext

Zwei Benutzergruppen arbeiten mit dem System:

- **Gesuchstellende** (Privatpersonen, Vereine, Firmen) nutzen das öffentliche Portal unter
  `bewilligungen.example.ch`. Sie melden sich mit dem Bürgerkonto der Stadt an.
- **Sachbearbeitende und Teamleitung** der Fachabteilung arbeiten im Backoffice unter
  `backoffice.bewilligungen.example.ch`, erreichbar nur aus dem Verwaltungsnetz.

Rund um das System stehen der Adressdienst, der Geodienst, der Signaturdienst, das Mail-Relay, das Finanzsystem und
der Kafka-Cluster der Stadtverwaltung. Andere Ämter (Stadtpolizei, Tiefbau, Stadtreinigung) erhalten die Entscheide
als Events und haben keinen direkten Zugriff auf unsere Datenbank.

## Komponenten

| Komponente      | Technologie               | Aufgabe                                                         |
|-----------------|---------------------------|-----------------------------------------------------------------|
| Portal          | Angular, statisch im CDN  | Online-Formular, Postfach, Statusanzeige für Gesuchstellende    |
| Backoffice      | Angular                   | Arbeitsliste, Prüfung, Entscheid, Suche                         |
| Backend         | Spring Boot, Java 21      | REST-API für beide Frontends, Fachlogik, Jobs                   |
| Datenbank       | PostgreSQL 16             | Gesuche, Statushistorie, Gebühren, Korrespondenz                |
| Dokumentablage  | S3-kompatibler Objektspeicher | Beilagen der Gesuchstellenden, signierte Verfügungen         |

Beide Frontends sprechen ausschliesslich mit dem Backend. Das Backend ist die einzige Komponente, die auf die
Datenbank und die Umsysteme zugreift.

## Architekturentscheide

Die Entscheide sind als ADR im Ordner `docs/adr/` abgelegt. Hier die wichtigsten in Kurzform.

### ADR-001: Ein Backend statt mehrerer Microservices

Wir betreiben ein einziges, modular aufgebautes Backend. Die Fachabteilung ist klein, das Team hat vier
Entwicklerinnen und Entwickler, und die Fachbereiche hängen eng zusammen: ein Statuswechsel löst Gebühren, Fristen
und eine Verfügung aus. Verteilte Transaktionen über mehrere Services hätten mehr Aufwand als Nutzen gebracht. Die
Module sind trotzdem klar getrennt: jedes Package (`gesuch`, `gebuehren`, `fristen`, `verfuegung`, ...) hat eine
öffentliche Fassade, und ArchUnit-Tests verhindern Zugriffe auf interne Klassen anderer Module. Sollte ein Modul
später eigenständig skalieren müssen, lässt es sich so herauslösen.

### ADR-002: Zwei getrennte Frontends

Portal und Backoffice sind getrennte Anwendungen. Das Portal ist öffentlich und muss barrierefrei und schlank sein;
das Backoffice ist ein internes Werkzeug mit vielen Tabellen und Filtern. Gemeinsame Komponenten liegen in einer
kleinen internen Bibliothek.

### ADR-003: Keine eigene Benutzerverwaltung

Anmeldung und Rollen kommen aus dem Identitätsdienst der Stadt (`login.example.ch`). Das Backend speichert nur die
technische Benutzer-ID und den Anzeigenamen.

### ADR-004: Verfügungen werden im Backend erzeugt

Die PDF-Erzeugung läuft im Backend und nicht in einem zentralen Dokumentenservice, weil die Vorlagen eng mit dem
Fachmodell verbunden sind und die Fachabteilung sie selbst pflegen will.

### ADR-005: Events statt Datenbankzugriff für andere Ämter

Andere Ämter abonnieren Kafka-Topics. So bleibt unser Datenmodell intern und kann sich ändern, ohne dass
Auswertungen anderer Ämter brechen.

## Qualitätsziele

1. **Nachvollziehbarkeit**: jeder Entscheid ist mit Person, Zeitpunkt und Begründung belegt.
2. **Verfügbarkeit in der Hauptsaison**: von Mai bis September gehen die meisten Gesuche ein.
3. **Änderbarkeit**: Tarife, Fristen und Vorlagen ändern sich politisch; sie sind Konfiguration, nicht Code.
