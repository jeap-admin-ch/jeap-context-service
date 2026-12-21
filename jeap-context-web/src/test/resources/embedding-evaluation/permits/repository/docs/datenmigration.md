# Datenmigration aus dem Altsystem

Bis zur Einführung des Bewilligungsportals wurden die Gesuche im Altsystem «Allmendo» geführt, einer
Datenbankanwendung, die seit vielen Jahren im Einsatz ist. Dieses Dokument beschreibt, welche Daten wir übernehmen,
wie die Felder abgebildet werden, wie wir die Daten bereinigen und wie die Umstellung am Stichtag abläuft. Die
Übernahme ist im Modul `bewilligung-migration` umgesetzt.

## Umfang

| Daten aus Allmendo                                  | Übernahme                              |
|-----------------------------------------------------|----------------------------------------|
| Offene Gesuche                                      | vollständig, mit Beilagen              |
| Abgeschlossene Gesuche der letzten zwei Jahre       | vollständig, ohne Korrespondenz        |
| Ältere abgeschlossene Gesuche                       | nur anonymisiert, für die Statistik    |
| Stammdaten der Organisationen                       | nach Bereinigung                       |
| Verfügungen als PDF                                 | als Beilage zum Gesuch, nicht neu signiert |
| Offene Rechnungen                                   | nein, bleiben im Finanzsystem          |

Die Grenze von zwei Jahren folgt den Aufbewahrungsregeln in [Datenschutz](datenschutz.md). Ältere Daten mit
Personenbezug übernehmen wir bewusst nicht.

## Mapping

Allmendo kennt andere Status als das neue Portal. Die Abbildung:

| Allmendo-Status | Bedeutung im Altsystem       | Neuer Status      |
|-----------------|------------------------------|-------------------|
| `NEU`           | erfasst                      | `EINGEREICHT`     |
| `BEA`           | in Bearbeitung               | `IN_PRUEFUNG`     |
| `WAR`           | wartet auf Unterlagen        | `RUECKFRAGE`      |
| `BEW`           | bewilligt                    | `BEWILLIGT`       |
| `ABG`           | abgelehnt                    | `ABGELEHNT`       |
| `ANN`, `STO`    | annulliert, storniert        | `ZURUECKGEZOGEN`  |

Weitere Regeln:

- Allmendo speichert nur einen Ort als Freitext. Für offene Gesuche zeichnet die Sachbearbeitung den Perimeter nach
  der Übernahme ein; für abgeschlossene Gesuche bleibt der Freitext im Feld «Ortsbeschreibung».
- Die Gesuchsnummern aus Allmendo bleiben als «Altnummer» erhalten und sind in der Suche auffindbar. Neue Nummern
  beginnen mit `G-`, Altnummern mit `A-`.
- Auflagen hat Allmendo als Freitext. Sie werden unverändert übernommen und als «Auflage aus Altsystem» markiert,
  nicht dem Auflagenkatalog zugeordnet.

## Bereinigung

Vor der Übernahme bereinigen wir die Daten in einer Zwischendatenbank, nicht im Altsystem:

1. **Dubletten**: Viele Vereine sind mehrfach erfasst, mit leicht anderem Namen. Ein Abgleich nach Name, Adresse und
   E-Mail schlägt Zusammenführungen vor; die Fachabteilung entscheidet in einer Liste.
2. **Adressen**: Alle Adressen gehen durch den Adressdienst. Nicht gefundene Adressen werden markiert und von Hand
   korrigiert.
3. **Unvollständige Gesuche**: Gesuche ohne Durchführungstag oder ohne Gesuchsteller werden nicht übernommen und in
   einem Bericht aufgelistet.

## Probeläufe

Wir machen mindestens drei vollständige Probeläufe auf der Abnahme-Umgebung, mit einer Kopie der Allmendo-Daten.
Jeder Lauf erzeugt einen Abgleichsbericht:

- Anzahl Gesuche pro Status im Altsystem und im neuen System,
- Summe der Gebühren pro Jahr,
- Liste der nicht übernommenen Datensätze mit Grund.

Die Fachabteilung prüft nach jedem Lauf eine Stichprobe von 50 Gesuchen im neuen Backoffice. Ein Probelauf gilt
als bestanden, wenn die Zahlen übereinstimmen und die Stichprobe ohne Fehler ist. Das Migrationsprogramm ist
wiederholbar: ein zweiter Lauf auf denselben Daten ergibt denselben Stand und keine Dubletten.

## Stichtag

Der Stichtag für die Umstellung ist ein Wochenende ausserhalb der Hauptsaison.

| Zeitpunkt           | Schritt                                                      |
|---------------------|--------------------------------------------------------------|
| Donnerstag 18.00    | Allmendo nur noch lesend; Gesuche per Telefon entgegennehmen |
| Freitag             | letzter Export, Bereinigung, Übernahme                       |
| Samstag             | Abgleichsbericht, Stichprobe durch die Fachabteilung         |
| Sonntag 12.00       | Entscheid über Go oder Rollback                              |
| Montag 07.00        | Bewilligungsportal offen für Gesuchstellende                 |

Bei einem Rollback bleibt Allmendo das führende System, und die Umstellung wird um mindestens zwei Wochen
verschoben. Nach einem erfolgreichen Stichtag bleibt Allmendo sechs Monate lang lesend verfügbar und wird dann
abgeschaltet.
