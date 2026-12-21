# Verfügung

Über jedes Gesuch wird mit einer Verfügung entschieden. Die Verfügung ist ein PDF-Dokument, das das Backend aus
Vorlagen erzeugt, elektronisch signiert und den Gesuchstellenden zustellt. Zuständig ist die Klasse
`VerfuegungErsteller` im Package `verfuegung`.

## Ablauf

1. Die Sachbearbeitung schliesst die Prüfung ab und wählt «Bewilligen» oder «Ablehnen».
2. Das Backend stellt die Daten der Verfügung zusammen und erzeugt einen **Entwurf** als PDF mit Wasserzeichen.
3. Die Sachbearbeitung kontrolliert den Entwurf in der Vorschau und gibt ihn frei (bei Vier-Augen-Fällen erst nach
   dem Visum).
4. Das Backend erzeugt das endgültige PDF, lässt es signieren und legt es in der Dokumentablage ab.
5. Die signierte Verfügung wird zugestellt; erst dann wechselt das Gesuch nach `BEWILLIGT` oder `ABGELEHNT`.

## Aufbau und Vorlagen

Die Vorlagen sind HTML-Dateien mit Thymeleaf-Ausdrücken unter `src/main/resources/vorlagen/verfuegung/`. Eine
Bibliothek wandelt das HTML in PDF/A-2b um, das für die Langzeitarchivierung geeignet ist. Schriften und Logo sind
eingebettet.

Eine Verfügung besteht aus diesen Teilen:

| Teil                     | Inhalt                                                             |
|--------------------------|--------------------------------------------------------------------|
| Kopf                     | Absender, Adressat, Gesuchsnummer, Datum                           |
| Sachverhalt              | Veranstaltung, Ort, Durchführungstage, Personenzahl                |
| Erwägungen               | Begründung, bei Ablehnung ausführlich                              |
| Dispositiv               | Entscheid, bei Bewilligung mit den Auflagen als nummerierte Liste  |
| Gebühren                 | Positionen und Total; Rechnung folgt separat                       |
| Rechtsmittelbelehrung    | Wie und wo der Entscheid angefochten werden kann                   |
| Unterschriftsblock       | Name der zuständigen Person, Hinweis auf die elektronische Signatur |

Es gibt eine Vorlage für Bewilligungen, eine für Ablehnungen und eine für Jahresbewilligungen von Märkten. Die
Fachadministration kann die Texte ändern; die Struktur ändert nur das Entwicklungsteam.

## Rechtsmittelbelehrung

Jede Verfügung enthält eine Rechtsmittelbelehrung. Der Text ist ein fester Baustein und kann pro Verfügung nicht
verändert werden:

> Gegen diese Verfügung kann innert 30 Tagen seit Zustellung beim Departement Sicherheit und Raum der Stadt
> Musterstadt schriftlich Einsprache erhoben werden. Die Einsprache muss einen Antrag und eine Begründung
> enthalten.

Die Frist läuft ab der Zustellung. Bei Zustellung ins Portal-Postfach gilt die Verfügung mit dem ersten Öffnen als
zugestellt, spätestens aber sieben Tage nach der Bereitstellung. Das Backend speichert beide Zeitpunkte.

## Elektronische Signatur

Das endgültige PDF wird mit dem elektronischen Amtssiegel der Fachabteilung versehen. Das Backend schickt dazu den
Hashwert des Dokuments an den Signaturdienst der Stadt (`signatur.example.ch`) und bettet die zurückgegebene Signatur
mit Zeitstempel ins PDF ein. Das Dokument selbst verlässt das Backend nicht.

- Die Signatur deckt das ganze Dokument; jede spätere Änderung macht sie ungültig.
- Antwortet der Signaturdienst nicht, bleibt die Verfügung im Zustand «Signatur ausstehend». Ein Job versucht es
  alle zehn Minuten erneut; die Gesuchstellenden merken davon nichts, ausser dass der Entscheid später eintrifft.
- Empfänger können die Signatur mit dem Validator der Stadt (`validator.example.ch`) prüfen.

## Versand

- **Mit Bürgerkonto**: Die Verfügung erscheint im Postfach des Portals, und die Gesuchstellenden erhalten eine
  E-Mail mit dem Hinweis darauf. Das PDF wird nicht per E-Mail verschickt.
- **Ohne Bürgerkonto** (von der Sachbearbeitung erfasste Gesuche): Das PDF geht über das Druckzentrum der Stadt als
  Brief per A-Post. Der Ausdruck trägt einen QR-Code, über den sich das signierte Original herunterladen lässt.

## Berichtigung

Eine signierte Verfügung ist unveränderlich. Muss sie korrigiert werden, erstellt die Sachbearbeitung eine
berichtigte Verfügung mit Verweis auf die ursprüngliche. Die neue ersetzt die alte, die Einsprachefrist beginnt neu.
