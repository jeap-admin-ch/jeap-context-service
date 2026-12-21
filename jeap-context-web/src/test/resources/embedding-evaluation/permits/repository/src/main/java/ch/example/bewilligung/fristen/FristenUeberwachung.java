package ch.example.bewilligung.fristen;

import ch.example.bewilligung.benachrichtigung.BenachrichtigungsAuftraege;
import ch.example.bewilligung.gesuch.GesuchFassade;
import ch.example.bewilligung.gesuch.GesuchStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;

/**
 * Überwacht jeden Morgen die laufenden Fristen der Rückfragen.
 * <p>
 * Pro offener Rückfrage verschickt der Job höchstens eine Erinnerung pro Tag: die erste nach
 * {@code erinnerungNachArbeitstagen} ohne Antwort, die zweite {@code letzteErinnerungVorAblauf} Arbeitstage vor
 * Ablauf. Ist die Frist samt Schonfrist abgelaufen, wird das Gesuch abgeschrieben. Verpasste Läufe holt der Job am
 * nächsten Morgen nach.
 * <p>
 * Ohne nachgeführte Feiertage für das laufende Jahr bricht der Job ab, statt mit falschen Arbeitstagen zu rechnen.
 */
@Component
public class FristenUeberwachung {

    private static final Logger log = LoggerFactory.getLogger(FristenUeberwachung.class);

    static final String BEGRUENDUNG_ABSCHREIBUNG = "Rückfrage nicht beantwortet";

    private final RueckfrageRepository rueckfragen;
    private final Arbeitstage arbeitstage;
    private final GesuchFassade gesuche;
    private final BenachrichtigungsAuftraege benachrichtigungen;
    private final FristenProperties properties;
    private final Clock clock;

    public FristenUeberwachung(RueckfrageRepository rueckfragen, Arbeitstage arbeitstage, GesuchFassade gesuche,
                               BenachrichtigungsAuftraege benachrichtigungen, FristenProperties properties,
                               Clock clock) {
        this.rueckfragen = rueckfragen;
        this.arbeitstage = arbeitstage;
        this.gesuche = gesuche;
        this.benachrichtigungen = benachrichtigungen;
        this.properties = properties;
        this.clock = clock;
    }

    @Scheduled(cron = "${bewilligung.fristen.ueberwachung-cron}")
    @Transactional
    public void ueberwacheRueckfragen() {
        LocalDate heute = LocalDate.now(clock);
        if (!arbeitstage.istKalenderNachgefuehrt(heute.getYear())) {
            log.error("Feiertage für {} fehlen, Fristen werden heute nicht geprüft", heute.getYear());
            return;
        }

        List<Rueckfrage> offene = rueckfragen.findeOffeneMitGesuchStatus(GesuchStatus.RUECKFRAGE);
        log.info("Fristenüberwachung: {} offene Rückfragen", offene.size());
        for (Rueckfrage rueckfrage : offene) {
            pruefe(rueckfrage, heute);
        }
    }

    void pruefe(Rueckfrage rueckfrage, LocalDate heute) {
        LocalDate fristEnde = rueckfrage.fristEnde();

        // Schonfrist: Antworten, die am Ablauftag spät eintreffen, werden noch berücksichtigt
        LocalDate abschreibenAb = arbeitstage.plusArbeitstage(fristEnde, properties.schonfristArbeitstage());
        if (heute.isAfter(abschreibenAb)) {
            schreibeAb(rueckfrage);
            return;
        }

        if (rueckfrage.erinnerungVersandtAm(heute)) {
            return; // höchstens eine Erinnerung pro Gesuch und Tag, auch beim Nachholen
        }

        int stufe = rueckfrage.erinnerungStufe();
        LocalDate ersteErinnerung = arbeitstage.plusArbeitstage(rueckfrage.gestelltAm(),
                properties.erinnerungNachArbeitstagen());
        LocalDate letzteErinnerung = arbeitstage.minusArbeitstage(fristEnde,
                properties.letzteErinnerungVorAblauf());

        if (stufe == 0 && !heute.isBefore(ersteErinnerung)) {
            erinnere(rueckfrage, 1, heute);
        } else if (stufe == 1 && !heute.isBefore(letzteErinnerung)) {
            erinnere(rueckfrage, 2, heute);
        }
    }

    private void erinnere(Rueckfrage rueckfrage, int neueStufe, LocalDate heute) {
        benachrichtigungen.erinnerungRueckfrage(rueckfrage.gesuchId(), rueckfrage.fristEnde());
        rueckfrage.erinnerungVersandt(neueStufe, heute);
        log.info("Erinnerung {} für Gesuch {} veranlasst", neueStufe, rueckfrage.gesuchsnummer());
    }

    private void schreibeAb(Rueckfrage rueckfrage) {
        gesuche.wechsleStatus(rueckfrage.gesuchId(), GesuchStatus.ZURUECKGEZOGEN, BEGRUENDUNG_ABSCHREIBUNG);
        rueckfrage.abgeschlossenDurchAbschreibung();
        log.info("Gesuch {} abgeschrieben, Rückfrage seit {} abgelaufen",
                rueckfrage.gesuchsnummer(), rueckfrage.fristEnde());
    }
}
