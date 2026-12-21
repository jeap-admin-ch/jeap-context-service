# Suche im Backoffice

Die Sachbearbeitenden müssen Gesuche schnell wiederfinden: wenn eine Gesuchstellerin anruft, wenn sie prüfen, ob ein
Platz an einem Tag schon belegt ist, oder wenn die Stadtpolizei nach allen Veranstaltungen eines Wochenendes fragt.
Dieses Dokument beschreibt die Suche im Backoffice.

## Suchfeld

Das Suchfeld oben im Backoffice durchsucht diese Felder:

- Gesuchsnummer (`G-2027-004711`) und Altnummer aus dem Altsystem (`A-...`),
- Name der Veranstaltung und Beschreibung,
- Name der Organisation und der Kontaktpersonen,
- Ortsbeschreibung und Name des Platzes oder der Strasse.

Eine vollständige Gesuchsnummer öffnet das Gesuch direkt. Alle anderen Eingaben sind eine Volltextsuche über die
PostgreSQL-Volltextsuche mit deutschem Wörterbuch, sodass «Märkte» auch «Markt» findet. Für Namen gibt es eine
zusätzliche Ähnlichkeitssuche mit Trigrammen, damit Tippfehler wie «Quartierferein» trotzdem zum Ziel führen.

Die Treffer sind nach Relevanz sortiert; Gesuche mit Treffer in der Gesuchsnummer oder im Namen der Veranstaltung
stehen zuoberst.

## Filter

Neben dem Suchfeld gibt es Filter, die sich mit dem Suchtext und untereinander kombinieren lassen:

| Filter              | Werte                                                        |
|---------------------|--------------------------------------------------------------|
| Status              | einer oder mehrere Status, «offen» fasst alle Nicht-Endstatus zusammen |
| Ort                 | Platz oder Strasse aus dem Ortsverzeichnis, Quartier, Zone   |
| Zeitraum            | Von-bis für die Durchführungstage                            |
| Eingangsdatum       | Von-bis für das Datum des Einreichens                        |
| Zuständig           | Person der Sachbearbeitung, «ich», «nicht zugewiesen»        |
| Art                 | Markt, Konzert, Strassenfest, Informationsstand, ...         |
| Personenzahl        | ab einer Anzahl                                              |

Der Filter **Zeitraum** findet ein Gesuch, wenn mindestens ein Durchführungstag im Zeitraum liegt. Ein Wochenmarkt
mit Jahresbewilligung erscheint also bei jeder Suche nach einem Markttag.

Der Filter **Ort** berücksichtigt den Perimeter: Wer nach «Rathausplatz» filtert, findet auch Veranstaltungen, deren
Perimeter den Rathausplatz nur teilweise berührt. Diese Prüfung macht die Datenbank mit der Geometrie des Platzes.

## Gespeicherte Suchen

Eine Kombination aus Suchtext und Filtern lässt sich unter einem Namen speichern, etwa «Meine offenen Gesuche» oder
«Grossanlässe nächste 30 Tage». Gespeicherte Suchen mit relativem Zeitraum werden bei jedem Öffnen neu berechnet. Die
Teamleitung kann eine gespeicherte Suche für das ganze Team freigeben.

## Ergebnisliste und Export

- Die Ergebnisliste zeigt Gesuchsnummer, Veranstaltung, Ort, ersten Durchführungstag, Status und zuständige Person.
- Angezeigt werden höchstens 500 Treffer. Gibt es mehr, verlangt das Backoffice einen engeren Filter.
- Die Liste lässt sich als CSV exportieren, zum Beispiel für die Wochenplanung mit der Stadtpolizei. Der Export
  enthält keine Kontaktdaten, nur Organisation, Veranstaltung, Ort und Tage.

## Technische Hinweise

Der Suchindex ist die Spalte `gesuch.suchtext` vom Typ `tsvector`, die ein Trigger bei jeder Änderung neu
berechnet. Anonymisierte Gesuche bleiben auffindbar, aber nur noch nach Ort, Art und Zeitraum. Die Suche ist für die
Rolle `GESUCHSTELLER` nicht verfügbar; im Portal sehen Gesuchstellende nur die Liste ihrer eigenen Gesuche.
