# Mehrsprachigkeit

Die Stadt Musterstadt kommuniziert mit der Bevölkerung in Deutsch, Französisch und Italienisch. Das Portal, die
E-Mails und die Verfügungen gibt es deshalb in allen drei Sprachen. Das Backoffice ist nur deutsch, weil die
Fachabteilung deutsch arbeitet.

## Sprache der Oberfläche

Beim ersten Besuch wählt das Portal die Sprache aus der Browsereinstellung, wenn es eine der drei ist, sonst
Deutsch. Die Gesuchstellenden können die Sprache oben rechts jederzeit wechseln; die Wahl wird im Bürgerkonto
gespeichert. Die Adresse enthält die Sprache (`/de/`, `/fr/`, `/it/`), damit Links in E-Mails in der richtigen
Sprache öffnen.

## Übersetzungsdateien

Alle Texte der Oberfläche stehen in Übersetzungsdateien, nie im Code:

```
bewilligung-portal/src/assets/i18n/de.json
bewilligung-portal/src/assets/i18n/fr.json
bewilligung-portal/src/assets/i18n/it.json
```

Die Schlüssel sind hierarchisch und auf Deutsch, nach Seite und Element:

```json
{
  "formular": {
    "veranstaltung": {
      "titel": "Angaben zur Veranstaltung",
      "personenzahl": "Erwartete Anzahl Personen"
    }
  }
}
```

Regeln:

- Neue Texte schreibt das Team auf Deutsch in `de.json`. Für Französisch und Italienisch trägt es vorläufig den
  deutschen Text mit dem Präfix `[ÜBERSETZEN]` ein.
- Der Übersetzungsdienst der Stadtverwaltung erhält vor jedem Release eine Liste aller Schlüssel mit diesem
  Präfix und liefert die Übersetzungen innert zehn Arbeitstagen.
- Die Pipeline prüft, dass alle drei Dateien dieselben Schlüssel haben. Vor einem Produktions-Release darf kein
  Präfix `[ÜBERSETZEN]` mehr vorkommen; sonst schlägt die Stufe «Qualität» fehl.
- Fehlt zur Laufzeit trotzdem ein Schlüssel, zeigt das Portal den deutschen Text statt des Schlüssels.

Fehlermeldungen des Backends haben einen Code (zum Beispiel `GESUCH_FRIST_UNTERSCHRITTEN`). Das Portal übersetzt
den Code; das Backend schickt nie fertige Texte an das Portal.

## Korrespondenzsprache

Jedes Gesuch hat eine **Korrespondenzsprache**. Sie wird beim Einreichen auf die aktuelle Sprache der Oberfläche
gesetzt und lässt sich im Formular ändern, etwa wenn eine Kontaktperson das Formular auf Deutsch ausfüllt, der
Verein aber französisch korrespondiert. Die Sachbearbeitung kann die Korrespondenzsprache im Backoffice ändern,
solange noch keine Verfügung erstellt ist.

Die Korrespondenzsprache bestimmt die Sprache von

- allen E-Mails zum Gesuch,
- der Verfügung und der Rechnung,
- den Mahnungen.

## Sprache der Verfügung

Die Verfügung wird in der Korrespondenzsprache erstellt, nicht in der Sprache der Sachbearbeitung. Dafür gibt es
jede Verfügungsvorlage und jede Auflage im Katalog in drei Sprachen. Die Sachbearbeitung schreibt die Begründung
aber auf Deutsch; bei Verfügungen in Französisch oder Italienisch übersetzt der Übersetzungsdienst die Begründung,
bevor die Verfügung signiert wird. Das Backoffice zeigt solche Verfügungen in der Liste «Übersetzung ausstehend».

Fehlt der Text einer Auflage in der Korrespondenzsprache, lässt sich die Verfügung nicht erstellen. Das Backoffice
nennt die betroffenen Auflagen; die Fachadministration ergänzt den Katalog.

## Was nicht übersetzt wird

- Angaben der Gesuchstellenden (Name der Veranstaltung, Beschreibung) bleiben in der Sprache, in der sie erfasst
  wurden.
- Ortsnamen, Strassen und Plätze haben in Musterstadt nur einen deutschen Namen.
- Das Backoffice, die Release Notes und diese Dokumentation sind nur deutsch.
