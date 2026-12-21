# Schnittstellen

Das Bewilligungsportal tauscht mit mehreren Umsystemen der Stadtverwaltung Daten aus. Dieses Dokument beschreibt
jede Schnittstelle mit Richtung, Technik und Verhalten bei Störungen. Alle Clients liegen im Backend im Package
`umsysteme`; ihre Adressen stehen in `application.yml` unter `bewilligung.umsysteme`.

## Übersicht

| Umsystem         | Richtung  | Technik            | Zweck                                         |
|------------------|-----------|--------------------|-----------------------------------------------|
| Adressdienst     | lesend    | REST               | Adressen prüfen und vervollständigen          |
| Geodienst        | lesend    | REST (GeoJSON)     | Perimeter, Fläche und Zone einer Veranstaltung |
| Kafka-Cluster    | schreibend| Kafka, Avro        | Events an andere Ämter                        |
| Finanzsystem     | beidseitig| SFTP               | Debitoren hin, Zahlungseingänge zurück        |
| Signaturdienst   | schreibend| REST               | Signatur der Verfügungen                      |
| Mail-Relay       | schreibend| SMTP               | E-Mails an Gesuchstellende                    |

## Adressdienst

Der Adressdienst (`adressen.example.ch`) kennt alle Gebäudeadressen der Stadt. Das Portal nutzt ihn für die
Autovervollständigung im Formular, das Backend prüft beim Einreichen jede Adresse noch einmal. Adressen ausserhalb
der Stadt sind erlaubt (Gesuchstellende von auswärts), werden dann aber nicht geprüft. Antwortet der Dienst nicht,
nimmt das Backend die Adresse ungeprüft an und markiert sie; die Sachbearbeitung sieht die Markierung im Gesuch.

## Geodienst

Im Formular zeichnen die Gesuchstellenden den belegten Perimeter auf einem Stadtplan ein. Das Portal schickt das
Polygon als GeoJSON an den Geodienst (`geodaten.example.ch`), der zurückgibt:

- die **Fläche in m²**, auf ganze Quadratmeter gerundet,
- die **Zone** (Altstadt, Park, Strasse, Platz), aus der sich Auflagen ableiten,
- **Konflikte** mit anderen Nutzungen am selben Ort und Tag, zum Beispiel Baustellen oder andere bewilligte
  Veranstaltungen.

Die Fläche aus dem Geodienst ist die verbindliche Grundlage für die Gebühren. Ist der Dienst nicht erreichbar, darf
die Fläche im Formular von Hand eingegeben werden; das Gesuch trägt dann den Vermerk «Fläche nicht geprüft», und die
Sachbearbeitung lässt den Perimeter vor dem Entscheid neu berechnen. Wer keine Karte bedienen kann, beschreibt den
Ort in Worten (siehe [Barrierefreiheit](barrierefreiheit.md)).

## Events an andere Ämter

Andere Ämter brauchen die Entscheide für ihre eigene Planung: die Stadtpolizei für Verkehr und Sicherheit, das
Tiefbauamt für Strassensperrungen, die Stadtreinigung für Container und Reinigung. Statt ihnen Zugriff auf unsere
Datenbank zu geben, publiziert das Backend Events auf Kafka-Topics:

| Topic                              | Wann publiziert                          | Wichtigste Felder                       |
|------------------------------------|------------------------------------------|-----------------------------------------|
| `bewilligung.veranstaltung-bewilligt.v1` | Versand einer positiven Verfügung  | Gesuchsnummer, Ort, Perimeter, Tage, Personenzahl, Auflagencodes |
| `bewilligung.veranstaltung-abgesagt.v1`  | Absage einer bewilligten Veranstaltung | Gesuchsnummer, Grund                |
| `bewilligung.gesuch-eingereicht.v1`      | Einreichen eines Grossanlasses     | Gesuchsnummer, Ort, Tage, Personenzahl   |

Regeln für die Events:

- Die Schemas sind Avro-Schemas und in der Schema-Registry der Stadt (`schema-registry.example.ch`) registriert.
  Änderungen müssen rückwärtskompatibel sein; ein inkompatibles Schema bekommt ein neues Topic mit `.v2`.
- Events enthalten keine Personendaten ausser dem Namen der Organisation; Kontaktpersonen, Adressen und E-Mail
  fehlen bewusst.
- Das Backend schreibt Events zuerst in die Tabelle `event_ausgang`, in derselben Transaktion wie den Statuswechsel,
  und ein Job publiziert sie. Die Reihenfolge pro Gesuch ist garantiert, weil die Gesuchsnummer der Schlüssel ist.

Die abonnierenden Ämter sind in der Tabelle unten aufgeführt. Ein neues Amt meldet sich beim Team Allmend; es erhält
Leserechte auf das Topic, nie Schreibrechte.

| Amt              | Topics                                     |
|------------------|--------------------------------------------|
| Stadtpolizei     | alle drei                                  |
| Tiefbauamt       | `veranstaltung-bewilligt`, `veranstaltung-abgesagt` |
| Stadtreinigung   | `veranstaltung-bewilligt`                  |
