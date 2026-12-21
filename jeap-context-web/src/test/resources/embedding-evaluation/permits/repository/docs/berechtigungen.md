# Berechtigungen

Wer im Bewilligungsportal was darf, ergibt sich aus der Rolle. Die Rollen werden im Identitätsdienst der Stadt
vergeben und kommen als Gruppen im Token mit; das Backend bildet sie auf seine eigenen Rollen ab. Eine Rolle wird
nie im Bewilligungsportal selbst vergeben.

## Rollen

| Rolle              | Gruppe im Identitätsdienst  | Wer                                          |
|--------------------|-----------------------------|----------------------------------------------|
| `GESUCHSTELLER`    | (jedes Bürgerkonto)         | Privatpersonen, Kontaktpersonen von Vereinen und Firmen |
| `SACHBEARBEITUNG`  | `BEW-Sachbearbeitung`       | Mitarbeitende der Fachabteilung              |
| `TEAMLEITUNG`      | `BEW-Teamleitung`           | Leiterin oder Leiter der Fachabteilung und Stellvertretung |
| `FACHADMIN`        | `BEW-Fachadmin`             | Pflege von Vorlagen, Auflagenkatalog, Feiertagen |

### Gesuchsteller/in

- sieht und bearbeitet nur die eigenen Gesuche und die Gesuche der eigenen Organisation;
- kann Entwürfe anlegen, Gesuche einreichen, Rückfragen beantworten und Gesuche zurückziehen;
- kann weitere Kontaktpersonen der Organisation einladen. Die erste Kontaktperson einer Organisation ist deren
  Verwalterin und kann Kontaktpersonen wieder entfernen.

### Sachbearbeitung

- sieht alle Gesuche;
- kann Gesuche übernehmen, prüfen, Rückfragen stellen, Auflagen festlegen und entscheiden;
- kann eine Bewilligung allein erteilen, solange kein Vier-Augen-Fall vorliegt (siehe unten);
- kann eigene Entscheide nicht selbst visieren.

### Teamleitung

- hat alle Rechte der Sachbearbeitung;
- weist Gesuche zu und verteilt die Gesuche abwesender Personen um;
- visiert Vier-Augen-Fälle;
- richtet Stellvertretungen ein.

## Vier-Augen-Prinzip

Bestimmte Bewilligungen brauchen eine zweite Person, bevor die Verfügung signiert wird. Ein Vier-Augen-Fall liegt
vor, wenn mindestens eine Bedingung erfüllt ist:

- die Gebühr übersteigt **CHF 2'000.00**;
- es werden mehr als **1'000 Personen** erwartet;
- die Bewilligung weicht von einer Standardauflage ab, etwa mit einer verlängerten Ruhezeit.

In diesen Fällen zeigt das Backoffice statt «Entscheiden» den Knopf «Zum Visum vorlegen». Das Gesuch erscheint dann
in der Liste «Zu visieren» der Teamleitung und aller Personen mit Visumsrecht. Erst nach dem Visum lässt sich die
Verfügung signieren. Wer das Gesuch bearbeitet hat, kann es nicht selbst visieren - auch nicht, wenn diese Person
selbst zur Teamleitung gehört. Das Visum wird mit Person und Zeitpunkt gespeichert und erscheint in der Verfügung
nicht, nur im Verlauf.

Weist die visierende Person das Gesuch zurück, geht es mit einem Kommentar an die Sachbearbeitung. Ablehnungen
brauchen kein Visum, weil sie keine Nutzung des öffentlichen Grundes erlauben.

## Stellvertretungen

Ist eine Sachbearbeiterin oder ein Sachbearbeiter abwesend, richtet die Teamleitung im Backoffice unter
«Stellvertretungen» eine Vertretung ein: vertretene Person, vertretende Person, Zeitraum. Während dieses Zeitraums

- sieht die vertretende Person die Arbeitsliste der vertretenen Person zusätzlich zur eigenen;
- gehen Antworten auf Rückfragen an beide;
- bleibt die vertretene Person zuständig; ihr Name erscheint weiterhin in der Verfügung, mit dem Zusatz «i. V.» der
  vertretenden Person, wenn diese entscheidet.

Die Teamleitung kann auch das **Visumsrecht** befristet an eine erfahrene Person der Sachbearbeitung übertragen,
zum Beispiel während der Ferien der Teamleitung. Eine solche Übertragung dauert höchstens 30 Tage und wird im
Verlauf protokolliert. Ohne aktive Übertragung bleibt das Visumsrecht bei der Teamleitung.

## Technische Umsetzung

Die Prüfungen stehen in `BerechtigungsPruefung` und werden in jedem Anwendungsfall aufgerufen, nicht nur in der
Oberfläche. Die Bedingungen des Vier-Augen-Prinzips liest das Backend aus `bewilligung.visum.*`.
