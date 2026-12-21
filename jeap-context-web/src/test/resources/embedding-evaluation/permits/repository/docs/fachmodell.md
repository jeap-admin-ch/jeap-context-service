# Fachmodell

Dieses Dokument legt die Begriffe fest, die Fachabteilung und Entwicklung gemeinsam verwenden. Die Begriffe
erscheinen so auch im Code: Klassen, Tabellen und API-Felder tragen die deutschen Fachbegriffe.

## Begriffe

### Gesuch

Das Gesuch ist der Antrag auf Nutzung des öffentlichen Grundes. Es wird im Portal erfasst und mit dem Einreichen
verbindlich. Jedes Gesuch erhält eine Gesuchsnummer im Format `G-2027-004711` (Jahr und laufende Nummer). Vor dem
Einreichen ist es ein **Entwurf**, den nur die Gesuchstellerin oder der Gesuchsteller sieht.

### Gesuchsteller/in

Die Person oder Organisation, die das Gesuch einreicht und Adressatin des Entscheids ist. Bei Vereinen und Firmen
unterscheiden wir die **Organisation** (Adressatin, Rechnungsempfängerin) und die **Kontaktperson**, die das Gesuch
im Portal bearbeitet. Eine Organisation kann mehrere Kontaktpersonen haben.

### Veranstaltung

Die Veranstaltung beschreibt, was auf dem öffentlichen Grund stattfindet: Art (Markt, Konzert, Strassenfest,
Informationsstand, ...), erwartete Personenzahl, Ort mit Perimeter und die **Durchführungstage**. Zu jedem
Durchführungstag gehören die Zeiten für Aufbau, Betrieb und Abbau.

### Bewilligung

Die Bewilligung ist das Recht, den öffentlichen Grund für die Veranstaltung zu nutzen. Sie gilt nur für den
beantragten Perimeter und die bewilligten Durchführungstage und ist nicht übertragbar.

### Auflage

Eine Auflage ist eine Bedingung, an die eine Bewilligung geknüpft ist, zum Beispiel eine Ruhezeit oder ein
Abfallkonzept. Auflagen werden aus einem Katalog gewählt und bei Bedarf angepasst.

### Verfügung

Die Verfügung ist das amtliche Dokument, mit dem über das Gesuch entschieden wird. Eine positive Verfügung enthält
die Bewilligung mit ihren Auflagen und die Gebühren; eine negative Verfügung enthält die Begründung der Ablehnung.

## Zusammenhänge

```
Gesuchsteller/in 1 ──── n Gesuch
Gesuch           1 ──── 1 Veranstaltung
Veranstaltung    1 ──── n Durchführungstag
Gesuch           1 ──── 0..1 Verfügung (gültige)
Verfügung        1 ──── 0..1 Bewilligung
Bewilligung      1 ──── n Auflage
```

Die wichtigsten Regeln:

- **Ein Gesuch, eine Veranstaltung.** Wer zwei verschiedene Anlässe durchführen will, reicht zwei Gesuche ein. Das
  Portal bietet dafür die Funktion «Gesuch kopieren» an.
- **Wiederkehrende Anlässe** wie ein Wochenmarkt sind eine einzige Veranstaltung mit vielen Durchführungstagen. Sie
  werden mit einer Verfügung pro Kalenderjahr bewilligt.
- **Eine gültige Verfügung pro Gesuch.** Wird eine Verfügung berichtigt, ersetzt die neue die alte; die alte bleibt
  als «ersetzt» in der Historie.
- **Keine Bewilligung ohne Verfügung.** Eine Bewilligung entsteht nur als Teil einer positiven Verfügung. Eine
  Ablehnung hat keine Bewilligung.
- **Auflagen gehören zur Bewilligung**, nicht zum Gesuch. Die Gesuchstellenden können im Gesuch zwar Massnahmen
  beschreiben (etwa ein eigenes Sicherheitskonzept), verbindlich werden sie aber erst als Auflage.

## Abgrenzungen

| Begriff im Alltag | Begriff im Fachmodell | Bemerkung                                         |
|-------------------|-----------------------|---------------------------------------------------|
| Antrag, Anmeldung | Gesuch                | «Antrag» nicht im Code verwenden                  |
| Anlass, Event     | Veranstaltung         | «Event» ist im Code für Kafka-Events reserviert   |
| Entscheid         | Verfügung             | Der Entscheid ist der Inhalt, die Verfügung das Dokument |
| Veranstalter/in   | Gesuchsteller/in      | Meist dieselbe Person, aber nicht zwingend        |

## Aggregate im Code

Das Aggregat `Gesuch` umfasst die Veranstaltung mit ihren Durchführungstagen und die Beilagen. Die `Verfügung` ist
ein eigenes Aggregat, weil sie nach der Signatur unveränderlich ist und eigene Versionen hat. Die Gebühren hängen an
der Verfügung, die Zahlungen an der Rechnung.
