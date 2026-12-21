# Barrierefreiheit

Das Online-Formular des Portals muss für alle Gesuchstellenden bedienbar sein, auch für Menschen mit einer
Seh-, Hör- oder motorischen Beeinträchtigung. Ziel ist die Konformität mit WCAG 2.1 auf Stufe AA. Dieses Dokument
beschreibt, worauf wir beim Formular achten und wie wir die Barrierefreiheit prüfen.

## Grundsätze

- **Eine Frage pro Schritt**: Das Formular ist in kurze Schritte aufgeteilt (Veranstaltung, Ort, Tage,
  Infrastruktur, Kontakt, Beilagen, Zusammenfassung). Jeder Schritt hat eine eigene Überschrift, und die
  Fortschrittsanzeige nennt den aktuellen Schritt auch als Text.
- **Beschriftete Felder**: Jedes Eingabefeld hat ein sichtbares Label. Platzhaltertext im Feld ersetzt nie das
  Label.
- **Verständliche Fehler**: Fehler werden beim Wechsel zum nächsten Schritt geprüft, nicht bei jeder Eingabe. Oben
  im Schritt erscheint eine Liste der Fehler mit Links zu den betroffenen Feldern; jedes Feld nennt seinen Fehler in
  Worten, nicht nur mit roter Farbe.
- **Kontrast**: Text hat einen Kontrast von mindestens 4.5:1, Bedienelemente und Fokusrahmen mindestens 3:1.
- **Zeitlimits**: Die Sitzung läuft nach 30 Minuten ohne Aktivität ab. Zwei Minuten vorher erscheint ein Dialog, mit
  dem sie sich verlängern lässt. Entwürfe werden bei jedem Schrittwechsel gespeichert, damit nichts verloren geht.

## Tastaturbedienung

Das ganze Formular lässt sich ohne Maus bedienen:

- Die Reihenfolge des Fokus folgt der sichtbaren Reihenfolge der Elemente.
- Der Fokus ist immer sichtbar, mit einem Rahmen von mindestens 2 Pixeln.
- Datumsfelder akzeptieren die Eingabe als Text (`14.06.2027`); der Kalender ist eine Ergänzung, keine
  Voraussetzung.
- Dialoge halten den Fokus, bis sie geschlossen werden, und geben ihn danach an das auslösende Element zurück.
- «Zum Inhalt springen» ist der erste Link jeder Seite.

### Die Karte

Die Karte, auf der der Perimeter eingezeichnet wird, ist mit Tastatur und Screenreader nur eingeschränkt nutzbar.
Deshalb gibt es immer eine Alternative: die Gesuchstellenden wählen einen Platz oder eine Strasse aus einer Liste
und beschreiben den belegten Bereich in Worten, mit ungefährer Fläche. Die Sachbearbeitung zeichnet den Perimeter
dann im Backoffice ein. Das Formular weist vor der Karte auf diese Möglichkeit hin.

## Screenreader

- Überschriften sind hierarchisch (`h1` pro Seite, `h2` pro Abschnitt), damit man mit dem Screenreader von
  Abschnitt zu Abschnitt springen kann.
- Gruppen von Feldern, etwa die Zeiten eines Durchführungstags, sind mit `fieldset` und `legend` beschriftet.
- Statusmeldungen wie «Entwurf gespeichert» werden über eine Live-Region angesagt, ohne den Fokus zu verschieben.
- Symbole ohne Text haben eine Beschriftung für den Screenreader; rein dekorative Bilder sind ausgeblendet.
- Hochgeladene Beilagen werden als Liste mit Dateiname, Grösse und «Entfernen»-Knopf angezeigt.

## Prüfungen

| Prüfung                         | Wann                       | Wer                                  |
|---------------------------------|----------------------------|--------------------------------------|
| Automatische Prüfung mit axe    | in jeder Pipeline, E2E-Tests | Pipeline, bricht bei Verstössen ab |
| Tastaturtest des Formulars      | vor jedem Release          | Team, nach Checkliste                |
| Test mit Screenreader           | vor jedem Release          | Team, mit NVDA und VoiceOver         |
| Externes Audit                  | einmal pro Jahr            | Fachstelle für Barrierefreiheit      |

Automatische Prüfungen finden nur einen Teil der Probleme. Die Checkliste für den Tastaturtest liegt in
`bewilligung-e2e/checklisten/tastatur.md` und wird nach jedem Audit ergänzt. Befunde aus dem Audit werden als
Tickets mit dem Label `a11y` erfasst und haben bei der Planung Vorrang.

## Für Entwicklerinnen und Entwickler

Neue Komponenten bauen wir mit den barrierefreien Basiskomponenten der internen Bibliothek, nicht mit eigenen
`div`-Konstrukten. Wer eine neue Komponente braucht, testet sie zuerst mit der Tastatur und dem Screenreader, bevor
sie im Formular eingesetzt wird.
