# Benachrichtigungen

Die Gesuchstellenden werden per E-Mail über jeden wichtigen Schritt ihres Gesuchs informiert. Dieses Dokument
beschreibt, welche E-Mails es gibt, wo ihre Vorlagen liegen, wie sie verschickt werden und was bei Versandfehlern
passiert.

## Anlässe

| Anlass                | Wann                                              | Inhalt                                          |
|-----------------------|---------------------------------------------------|-------------------------------------------------|
| Eingangsbestätigung   | sofort nach dem Einreichen                        | Gesuchsnummer, Zusammenfassung, nächste Schritte |
| Rückfrage             | wenn die Sachbearbeitung eine Rückfrage stellt    | Frage, Antwortfrist, Link ins Portal            |
| Erinnerung            | gemäss [Fristen](fristen.md)                      | Hinweis auf die offene Rückfrage                |
| Entscheid             | nach dem Versand der Verfügung                    | Hinweis, dass die Verfügung im Postfach liegt   |
| Rückzug               | nach einem Rückzug oder einer Abschreibung        | Bestätigung mit Datum und Grund                 |
| Neue Kontaktperson    | wenn eine Organisation jemanden einlädt           | Einladungslink, 7 Tage gültig                   |

Die E-Mails enthalten nie Personendaten Dritter, keine Beilagen und keine Verfügung als Anhang. Sie verweisen immer
ins Portal, wo sich die Gesuchstellenden anmelden müssen.

## Empfänger

Die E-Mail geht an die Kontaktperson, die das Gesuch eingereicht hat. Bei Organisationen kann zusätzlich eine
Sammeladresse hinterlegt sein, die eine Kopie erhält. Gesuchstellende können im Portal unter «Einstellungen» keine
der E-Mails abbestellen, weil sie Teil des Verfahrens sind; sie können aber die Adresse ändern.

## Vorlagen

Die Vorlagen liegen unter `src/main/resources/vorlagen/mail/`, eine Datei pro Anlass und Sprache, zum Beispiel
`eingangsbestaetigung_de.html` und `eingangsbestaetigung_fr.html`. Jede Vorlage hat einen Betreff und einen
Textteil; Platzhalter wie `[[${gesuch.nummer}]]` oder `[[${rueckfrage.frist}]]` werden beim Versand gefüllt.

Regeln für die Vorlagen:

- Absender ist immer `noreply@bewilligungen.example.ch`; Antworten auf diese Adresse werden nicht gelesen. Die
  Signatur nennt die Telefonnummer der Fachabteilung.
- Der Betreff beginnt mit der Gesuchsnummer, damit die Gesuchstellenden ihre Post zuordnen können.
- Jede Vorlage gibt es in Deutsch, Französisch und Italienisch; es wird die Korrespondenzsprache des Gesuchs
  verwendet.

## Versand

Das Backend schickt E-Mails nicht direkt aus dem Anwendungsfall. Es schreibt einen Versandauftrag in die Tabelle
`mail_auftrag`, in derselben Transaktion wie die fachliche Änderung. Der Versandjob liest jede Minute die offenen
Aufträge und übergibt sie über SMTP an das Mail-Relay der Stadt (`mail-relay.example.ch`). So geht keine E-Mail
verloren, wenn das Relay kurz nicht erreichbar ist, und es wird keine E-Mail verschickt, wenn die fachliche Änderung
fehlschlägt.

## Versandfehler

| Fehler                                 | Verhalten                                                      |
|----------------------------------------|----------------------------------------------------------------|
| Relay nicht erreichbar                 | neuer Versuch nach 1, 5 und 30 Minuten, danach `FEHLGESCHLAGEN` |
| Adresse abgewiesen (Hard Bounce)       | sofort `FEHLGESCHLAGEN`, Adresse wird als ungültig markiert    |
| Postfach voll (Soft Bounce)            | neuer Versuch nach 4 Stunden, höchstens dreimal                |

Fehlgeschlagene E-Mails sieht die Sachbearbeitung im Backoffice im Gesuch unter dem Reiter «Korrespondenz»: jede
E-Mail mit Zeitpunkt, Empfänger und Versandstatus, die fehlgeschlagenen rot markiert, mit dem Fehlertext des Relays.
Von dort aus kann sie

- die E-Mail nach einer Korrektur der Adresse erneut senden,
- den Inhalt als PDF herunterladen, um ihn per Post zu schicken,
- vermerken, dass die Gesuchstellenden telefonisch informiert wurden.

Meldet sich jemand, eine E-Mail nie erhalten zu haben, steht unter «Korrespondenz» auch, ob das Relay die E-Mail
angenommen hat. Ist sie dort als «zugestellt» vermerkt, liegt das Problem meist im Spamfilter der Empfängerin.

Eine ungültig markierte Adresse wird bei den nächsten Anlässen übersprungen, bis die Gesuchstellenden sie im Portal
bestätigen oder ändern.
