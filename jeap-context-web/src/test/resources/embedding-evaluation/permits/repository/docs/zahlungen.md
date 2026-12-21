# Zahlungen

Nach einer Bewilligung stellt die Fachabteilung die Gebühren in Rechnung. Dieses Dokument beschreibt, wie die
Rechnung entsteht, wie Zahlungseingänge den Rechnungen zugeordnet werden und wie das Mahnwesen funktioniert. Wie
die Höhe der Gebühr berechnet wird, steht in [Gebühren](gebuehren.md).

## Rechnung

Die Rechnung wird erzeugt, sobald die positive Verfügung versandt ist. Sie ist ein eigenes PDF mit
QR-Rechnung im Zahlteil und liegt wie die Verfügung im Postfach des Portals.

- **Zahlungsfrist**: 30 Tage ab Rechnungsdatum, spätestens aber 5 Tage vor dem ersten Durchführungstag. Ist die
  Veranstaltung näher, ist die Rechnung sofort fällig.
- **Referenz**: Jede Rechnung hat eine 27-stellige QR-Referenz. Sie setzt sich aus dem Präfix der Fachabteilung,
  der Gesuchsnummer, einer laufenden Rechnungsnummer und der Prüfziffer zusammen.
- **Rechnungsempfänger** ist die Organisation, nicht die Kontaktperson. Eine abweichende Rechnungsadresse kann im
  Gesuch angegeben werden.

Die Rechnung wird zusätzlich als Debitor ins Finanzsystem der Stadt übertragen. Das Finanzsystem führt die
Buchhaltung, das Bewilligungsportal den fachlichen Stand der Zahlung.

## Zahlungseingang und Abgleich

Die Bank liefert die Zahlungseingänge jeden Werktag als camt.054-Datei an das Finanzsystem, das sie um 06.00 Uhr auf
einem SFTP-Verzeichnis für uns bereitstellt. Der Job `ZahlungsImport` liest die Datei um 06.15 Uhr und gleicht jede
Gutschrift ab:

| Fall                                  | Verhalten                                                   |
|---------------------------------------|-------------------------------------------------------------|
| Referenz passt, Betrag stimmt         | Rechnung wird `BEZAHLT`                                     |
| Referenz passt, Betrag zu tief        | Rechnung wird `TEILBEZAHLT`, Restbetrag bleibt offen        |
| Referenz passt, Betrag zu hoch        | Rechnung wird `BEZAHLT`, Überschuss auf die Klärungsliste   |
| Referenz unbekannt oder fehlt         | Gutschrift auf die Klärungsliste                            |

Der Abgleich läuft also erst am Morgen nach dem Zahlungseingang bei der Bank. Zahlungen am Freitagnachmittag
erscheinen deshalb oft erst am Dienstag als bezahlt. Wer per Bankauftrag ohne QR-Referenz zahlt oder die Referenz
abtippt und sich vertippt, landet auf der Klärungsliste.

### Klärungsliste

Die Klärungsliste «Ungeklärte Zahlungen» im Backoffice zeigt Gutschriften, die keiner Rechnung automatisch
zugeordnet werden konnten, mit Auftraggeber, Betrag und Mitteilungstext. Die Sachbearbeitung sucht die passende
Rechnung und ordnet die Gutschrift von Hand zu. Überschüsse werden nach Rücksprache zurückerstattet. Die Liste
sollte jeden Freitag leer sein.

## Mahnwesen

Ist eine Rechnung nach Ablauf der Zahlungsfrist nicht bezahlt, startet das Mahnwesen:

1. **Zahlungserinnerung** 10 Tage nach Fälligkeit, ohne Gebühr.
2. **1. Mahnung** 20 Tage nach der Zahlungserinnerung, mit Mahngebühr CHF 20.00.
3. **Übergabe an das Inkasso** der Finanzverwaltung 30 Tage nach der 1. Mahnung. Ab dann ist die Fachabteilung
   nicht mehr zuständig; der Fall erscheint im Gesuch als «im Inkasso».

Solange eine Rechnung einer Organisation im Inkasso ist, zeigt das Backoffice bei jedem neuen Gesuch dieser
Organisation einen Hinweis. Die Sachbearbeitung kann dann Vorauszahlung verlangen. Mahnungen werden als Brief und
im Postfach zugestellt.

## Rückerstattung

Wird eine Veranstaltung nach der Bewilligung abgesagt, wird die Gebühr ohne die Grundgebühr zurückerstattet, wenn
die Absage mindestens 5 Tage vor dem ersten Durchführungstag eingeht. Die Rückerstattung löst die Sachbearbeitung im
Gesuch aus; die Auszahlung macht das Finanzsystem.
