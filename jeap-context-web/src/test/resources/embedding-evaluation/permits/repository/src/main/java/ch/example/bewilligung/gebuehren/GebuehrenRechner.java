package ch.example.bewilligung.gebuehren;

import ch.example.bewilligung.gesuch.Veranstaltung;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/**
 * Berechnet die Gebühr für eine Bewilligung nach dem Gebührentarif.
 * <p>
 * Die Gebühr besteht aus der Grundgebühr, dem gestaffelten Flächenzuschlag und dem Dauerzuschlag.
 * Gemeinnützige Organisationen erhalten eine Ermässigung auf die Zuschläge, nicht auf die Grundgebühr.
 * Erst das Total wird auf 5 Rappen gerundet, die Positionen bleiben ungerundet.
 * <p>
 * Die Ansätze kommen aus {@link GebuehrenTarif}, der Tarifversion, die am Tag des Einreichens gültig war.
 */
@Component
public class GebuehrenRechner {

    private static final BigDecimal FUENF_RAPPEN = new BigDecimal("0.05");
    private static final BigDecimal HALBER_TAG = new BigDecimal("0.5");
    private static final int RECHENGENAUIGKEIT = 4;

    private final GebuehrenTarifVerzeichnis tarife;

    public GebuehrenRechner(GebuehrenTarifVerzeichnis tarife) {
        this.tarife = tarife;
    }

    /**
     * Berechnet die Gebühr für die Veranstaltung eines Gesuchs.
     *
     * @param veranstaltung    die Veranstaltung mit Fläche und Durchführungstagen
     * @param gemeinnuetzig    ob die Sachbearbeitung die Ermässigung für gemeinnützige Organisationen bestätigt hat
     * @return die Gebühr mit allen Positionen und dem gerundeten Total
     */
    public Gebuehr berechne(Veranstaltung veranstaltung, boolean gemeinnuetzig) {
        GebuehrenTarif tarif = tarife.gueltigAm(veranstaltung.eingereichtAm());
        List<GebuehrenPosition> positionen = new ArrayList<>();

        positionen.add(new GebuehrenPosition("Grundgebühr", tarif.grundgebuehr()));

        BigDecimal flaechenTage = flaechenTage(veranstaltung);
        BigDecimal flaechenzuschlag = flaechenzuschlag(veranstaltung.flaecheM2(), flaechenTage, tarif);
        positionen.add(new GebuehrenPosition("Flächenzuschlag", flaechenzuschlag));

        BigDecimal dauerzuschlag = dauerzuschlag(veranstaltung.anzahlVeranstaltungstage(), tarif);
        positionen.add(new GebuehrenPosition("Dauerzuschlag", dauerzuschlag));

        if (gemeinnuetzig) {
            // Ermässigung nur auf die Zuschläge; die Grundgebühr deckt den Aufwand der Prüfung
            BigDecimal ermaessigung = flaechenzuschlag.add(dauerzuschlag)
                    .multiply(tarif.ermaessigungGemeinnuetzig())
                    .setScale(RECHENGENAUIGKEIT, RoundingMode.HALF_UP)
                    .negate();
            positionen.add(new GebuehrenPosition("Ermässigung gemeinnützige Organisation", ermaessigung));
        }

        BigDecimal summe = positionen.stream()
                .map(GebuehrenPosition::betrag)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal begrenzt = summe.max(tarif.grundgebuehr()).min(tarif.hoechstgebuehr());

        return new Gebuehr(positionen, rundeAufFuenfRappen(begrenzt), tarif.version());
    }

    /**
     * Veranstaltungstage zählen voll, reine Auf- und Abbautage halb.
     */
    private BigDecimal flaechenTage(Veranstaltung veranstaltung) {
        BigDecimal volleTage = BigDecimal.valueOf(veranstaltung.anzahlVeranstaltungstage());
        BigDecimal aufbauUndAbbau = BigDecimal.valueOf(veranstaltung.anzahlAufUndAbbautage()).multiply(HALBER_TAG);
        return volleTage.add(aufbauUndAbbau);
    }

    /**
     * Gestaffelter Zuschlag: die ersten Quadratmeter sind frei, dann gilt der Ansatz der Stufe für den Anteil
     * innerhalb der Stufe, wie bei einem Stufentarif.
     */
    BigDecimal flaechenzuschlag(int flaecheM2, BigDecimal tage, GebuehrenTarif tarif) {
        int freiBis = tarif.freiflaecheM2();          // 50 m²
        int stufeBis = tarif.ersteStufeBisM2();       // 500 m²

        int ersteStufe = Math.max(0, Math.min(flaecheM2, stufeBis) - freiBis);
        int zweiteStufe = Math.max(0, flaecheM2 - stufeBis);

        BigDecimal proTag = tarif.ansatzErsteStufe().multiply(BigDecimal.valueOf(ersteStufe))
                .add(tarif.ansatzZweiteStufe().multiply(BigDecimal.valueOf(zweiteStufe)));
        return proTag.multiply(tage).setScale(RECHENGENAUIGKEIT, RoundingMode.HALF_UP);
    }

    /**
     * Ab dem dritten Veranstaltungstag kommt pro Tag ein fester Betrag dazu. Auf- und Abbautage zählen nicht.
     */
    BigDecimal dauerzuschlag(int veranstaltungstage, GebuehrenTarif tarif) {
        int zuschlagsTage = Math.max(0, veranstaltungstage - (tarif.dauerzuschlagAbTag() - 1));
        return tarif.dauerzuschlagProTag().multiply(BigDecimal.valueOf(zuschlagsTage));
    }

    /**
     * Rundet kaufmännisch auf 5 Rappen: 213.82 wird zu 213.80, 213.83 zu 213.85.
     */
    static BigDecimal rundeAufFuenfRappen(BigDecimal betrag) {
        return betrag.divide(FUENF_RAPPEN, 0, RoundingMode.HALF_UP)
                .multiply(FUENF_RAPPEN)
                .setScale(2, RoundingMode.UNNECESSARY);
    }
}
