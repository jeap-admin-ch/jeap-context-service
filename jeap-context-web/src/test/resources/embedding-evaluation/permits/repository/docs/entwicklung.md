# Entwicklung

Dieses Dokument hilft neuen Teammitgliedern, das Bewilligungsportal lokal zu starten, und hält die Konventionen
fest, auf die sich das Team Allmend geeinigt hat.

## Voraussetzungen

- Java 21 (Temurin), Maven über den mitgelieferten Wrapper `./mvnw`
- Node.js 20 und npm
- Docker mit Docker Compose
- Zugriff auf die interne Registry `registry.example.ch` für die Basis-Images

## Lokale Umgebung

`compose.yaml` im Wurzelverzeichnis startet alles, was das Backend braucht:

| Dienst       | Port   | Zweck                                                |
|--------------|--------|------------------------------------------------------|
| PostgreSQL   | 5432   | Datenbank `bewilligung`, Benutzer und Passwort `lokal` |
| Kafka        | 9092   | Topics werden beim Start des Backends angelegt       |
| Mailpit      | 8025   | fängt alle E-Mails ab, Weboberfläche im Browser      |
| Simulatoren  | 8090   | Adressdienst, Geodienst, Signaturdienst              |
| OAuth-Mock   | 8180   | Anmeldung mit lokalen Testbenutzern                  |

```bash
docker compose up -d
./mvnw -pl bewilligung-backend spring-boot:run -Dspring-boot.run.profiles=lokal,testdaten
```

Das Profil `lokal` verbindet das Backend mit den Diensten aus `compose.yaml`. Die Frontends starten mit `npm start`
in ihrem Verzeichnis und leiten API-Aufrufe über einen Proxy an `localhost:8080` weiter.

### Testbenutzer

| Benutzer          | Passwort | Rolle                |
|-------------------|----------|----------------------|
| `gesuchsteller`   | `test`   | `GESUCHSTELLER`      |
| `sachbearbeitung` | `test`   | `SACHBEARBEITUNG`    |
| `teamleitung`     | `test`   | `TEAMLEITUNG`        |
| `fachadmin`       | `test`   | `FACHADMIN`          |

## Testdaten

Das Profil `testdaten` legt beim Start rund 200 synthetische Gesuche in allen Status an, verteilt auf die Plätze
der Stadt und das ganze Jahr. Die Daten erzeugt `TestdatenGenerator` mit festem Startwert, damit alle im Team
dieselben Gesuche sehen. Namen und Adressen sind erfunden und stammen aus einer festen Liste.

Echte Daten aus der Produktion haben auf Entwickler-Rechnern nichts zu suchen, auch nicht anonymisiert. Wer einen
Fehler mit Produktionsdaten nachstellen muss, baut den Fall mit synthetischen Daten nach. Für Integrationstests
verwenden wir Testcontainers und die Builder unter `src/test/java/.../testdaten`.

## Code-Konventionen

### Sprache im Code

- **Fachbegriffe deutsch**: Klassen, Methoden und Felder der Fachlogik heissen wie im
  [Fachmodell](fachmodell.md): `Gesuch`, `Durchfuehrungstag`, `berechneGebuehr()`. Umlaute schreiben wir im Code als
  `ae`, `oe`, `ue`.
- **Technik englisch**: Was es in jeder Anwendung gibt, bleibt englisch: `Repository`, `Controller`, `Config`,
  `Mapper`. Also `GesuchRepository`, nicht `GesuchAblage`.
- Kommentare und Javadoc sind deutsch. Log-Meldungen sind deutsch und enthalten die Gesuchsnummer, nie Personendaten.

### Struktur

- Ein Package pro Fachbereich direkt unter `ch.example.bewilligung`. Jedes Package hat eine Fassade als einzigen
  öffentlichen Einstieg; ArchUnit-Tests prüfen das.
- Geldbeträge sind immer `BigDecimal` mit der Klasse `Franken`, nie `double`.
- Datum und Zeit kommen aus einer injizierten `Clock`, damit Tests Fristen und Termine steuern können.

### Formatierung und Reviews

- Die Formatierung prüft die Pipeline mit Spotless; `./mvnw spotless:apply` korrigiert sie lokal.
- Jede Änderung läuft über einen Pull Request mit mindestens einem Review. Der Branch heisst nach dem Ticket,
  zum Beispiel `feature/BEW-412-rueckfrage-verlaengern`.
- Commit-Messages beginnen mit der Ticketnummer: `BEW-412: Frist einer Rückfrage verlängern`.
- Ein Pull Request ohne Tests für neue Fachlogik wird nicht gemergt.

## Häufige Probleme

- **Backend startet nicht, Port 5432 belegt**: Eine andere lokale PostgreSQL läuft. Stoppen oder in
  `compose.yaml` den Port ändern.
- **Keine E-Mails sichtbar**: Mailpit unter `http://localhost:8025` öffnen; das Backend verschickt nie echte E-Mails
  im Profil `lokal`.
