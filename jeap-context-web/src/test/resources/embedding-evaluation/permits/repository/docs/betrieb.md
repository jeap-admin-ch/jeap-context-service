# Betrieb

Dieses Dokument richtet sich an das Team Allmend und an alle, die Pikett haben. Es beschreibt das Monitoring, die
Alarme, den Pikettdienst und das Vorgehen bei Störungen.

## Monitoring

Das Dashboard «Bewilligungsportal» unter `monitoring.example.ch` zeigt neben den technischen Kennzahlen (Antwortzeiten,
Fehlerquote, Speicher) auch fachliche Kennzahlen:

- Anzahl Gesuche pro Status und wie lange sie schon in diesem Status sind,
- Grösse der Mail-Warteschlange (`mail_auftrag` mit Status `OFFEN`),
- Verfügungen mit Status «Signatur ausstehend»,
- Zeitpunkt des letzten erfolgreichen Laufs jedes Jobs (Fristen, Zahlungsimport, Versand, Anonymisierung).

Die fachlichen Kennzahlen sind oft das erste Zeichen eines Problems: ein Umsystem kann technisch erreichbar sein und
trotzdem nichts verarbeiten.

## Alarme

| Alarm                         | Bedingung                                                    | Dringlichkeit |
|-------------------------------|--------------------------------------------------------------|---------------|
| `BackendDown`                 | Health-Check schlägt 3 Minuten lang fehl                     | hoch          |
| `GesucheHaengen`              | Gesuche seit mehr als 3 Arbeitstagen in `EINGEREICHT`, oder Verfügungen über 1 Stunde in «Signatur ausstehend» | mittel |
| `MailQueueVoll`               | mehr als 200 offene Versandaufträge oder ältester über 30 Minuten | mittel   |
| `ZahlungsImportFehlt`         | kein erfolgreicher Zahlungsimport bis 07.00 an einem Werktag | niedrig       |
| `FristenJobFehlt`             | Fristenüberwachung bis 06.30 nicht gelaufen                  | mittel        |

Hohe Alarme gehen per SMS an die Pikettperson, mittlere und niedrige in den Team-Kanal.

## Pikett

- **Bürozeiten** Montag bis Freitag, 07.00 bis 18.00 Uhr: das Team, wer gerade Pikett hat.
- **Hauptsaison** (Mai bis September) zusätzlich Samstag und Sonntag 08.00 bis 20.00 Uhr, weil am Wochenende viele
  Veranstaltungen stattfinden und Kontrollen vor Ort Zugriff auf das Backoffice brauchen.
- Ausserhalb dieser Zeiten gibt es kein Pikett; das Portal nimmt Gesuche aber weiterhin entgegen.

Der Pikettplan liegt im Team-Wiki. Wer Pikett hat, trägt das Pikett-Telefon und muss innert 30 Minuten reagieren.

## Runbook

### Gesuche kommen nicht weiter

Meldet `GesucheHaengen` Gesuche, die zu lange in `EINGEREICHT` stehen:

1. Im Backoffice die Arbeitsliste «Nicht zugewiesen» öffnen. Liegen dort viele Gesuche, ist es meist kein
   technisches Problem, sondern die Zuweisung fehlt (Ferien, Krankheit). Teamleitung informieren.
2. Sind die Gesuche zugewiesen, aber der Status hat nicht gewechselt: im Log nach
   `UnzulaessigerStatuswechselException` oder Fehlern beim Speichern suchen.

Hängen Verfügungen in «Signatur ausstehend»:

1. Erreichbarkeit des Signaturdienstes prüfen (`signatur.example.ch/health`).
2. Ist der Dienst gestört, beim Service Desk der Stadt ein Ticket eröffnen. Nichts weiter tun: der Job holt die
   Signaturen nach, sobald der Dienst wieder läuft.
3. Läuft der Dienst, aber der Job nicht: Zeitpunkt des letzten Laufs im Dashboard prüfen und das Backend neu
   starten.

### Mail-Warteschlange voll

1. Erreichbarkeit von `mail-relay.example.ch` auf Port 587 prüfen.
2. Ist das Relay gestört, Ticket beim Service Desk. Die Aufträge bleiben erhalten und werden nachgeholt.
3. Wächst die Warteschlange trotz erreichbarem Relay, im Log des Versandjobs nach Authentifizierungsfehlern suchen;
   oft ist das Passwort des technischen Kontos abgelaufen.

### Backend nicht erreichbar

1. Status der Container prüfen und Logs der letzten Minuten ansehen.
2. Ist die Datenbank nicht erreichbar, DB-Team alarmieren.
3. Kommt das Backend nicht innert 30 Minuten zurück, Fachabteilung informieren; sie schaltet auf dem Portal die
   Störungsmeldung ein.

Nach jeder Störung mit Auswirkung auf Gesuchstellende schreibt die Pikettperson innert zwei Arbeitstagen einen
kurzen Störungsbericht ins Team-Wiki.
