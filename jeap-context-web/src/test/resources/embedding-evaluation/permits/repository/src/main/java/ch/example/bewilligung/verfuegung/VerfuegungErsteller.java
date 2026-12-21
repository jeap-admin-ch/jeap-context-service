package ch.example.bewilligung.verfuegung;

import ch.example.bewilligung.ablage.DokumentAblage;
import ch.example.bewilligung.gesuch.Gesuch;
import ch.example.bewilligung.gesuch.GesuchStatus;
import ch.example.bewilligung.umsysteme.signatur.SignaturClient;
import ch.example.bewilligung.umsysteme.signatur.SignaturNichtVerfuegbarException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.Locale;

/**
 * Erstellt die Verfügung zu einem Gesuch: Entwurf mit Wasserzeichen, endgültiges PDF/A, Signatur und Übergabe an
 * den Versand.
 * <p>
 * Die Vorlage hängt vom Entscheid ab (Bewilligung, Ablehnung, Jahresbewilligung Markt), die Sprache von der
 * Korrespondenzsprache des Gesuchs. Die Rechtsmittelbelehrung ist ein fester Baustein der Vorlage und wird hier
 * nicht verändert.
 * <p>
 * Nach der Signatur ist eine Verfügung unveränderlich. Eine Korrektur ist eine neue, berichtigte Verfügung, die die
 * alte ersetzt.
 */
@Component
public class VerfuegungErsteller {

    private static final Logger log = LoggerFactory.getLogger(VerfuegungErsteller.class);

    private final VerfuegungsDatenSammler datenSammler;
    private final VorlagenRenderer renderer;
    private final PdfKonverter pdfKonverter;
    private final SignaturClient signaturClient;
    private final DokumentAblage ablage;
    private final VerfuegungRepository verfuegungen;
    private final VerfuegungVersand versand;
    private final Clock clock;

    public VerfuegungErsteller(VerfuegungsDatenSammler datenSammler, VorlagenRenderer renderer,
                               PdfKonverter pdfKonverter, SignaturClient signaturClient, DokumentAblage ablage,
                               VerfuegungRepository verfuegungen, VerfuegungVersand versand, Clock clock) {
        this.datenSammler = datenSammler;
        this.renderer = renderer;
        this.pdfKonverter = pdfKonverter;
        this.signaturClient = signaturClient;
        this.ablage = ablage;
        this.verfuegungen = verfuegungen;
        this.versand = versand;
        this.clock = clock;
    }

    /**
     * Erzeugt einen Entwurf für die Vorschau im Backoffice. Der Entwurf trägt ein Wasserzeichen und wird nicht
     * signiert.
     */
    public byte[] erstelleEntwurf(Gesuch gesuch, Entscheid entscheid) {
        VerfuegungsDaten daten = datenSammler.sammle(gesuch, entscheid);
        String html = renderer.render(vorlageFuer(entscheid), daten, sprache(gesuch));
        return pdfKonverter.alsEntwurf(html);
    }

    /**
     * Erstellt die endgültige Verfügung, lässt sie signieren und übergibt sie dem Versand.
     * <p>
     * Ist der Signaturdienst nicht erreichbar, bleibt die Verfügung im Zustand «Signatur ausstehend»; der Job
     * {@link AusstehendeSignaturen} versucht es später erneut.
     */
    public Verfuegung erstelleEndgueltig(Gesuch gesuch, Entscheid entscheid) {
        if (gesuch.status() != GesuchStatus.IN_PRUEFUNG) {
            throw new IllegalStateException("Verfügung nur für Gesuche in Prüfung: " + gesuch.nummer());
        }
        if (entscheid.brauchtVisum() && !entscheid.istVisiert()) {
            throw new VisumFehltException(gesuch.nummer());
        }

        VerfuegungsDaten daten = datenSammler.sammle(gesuch, entscheid);
        String html = renderer.render(vorlageFuer(entscheid), daten, sprache(gesuch));
        byte[] pdf = pdfKonverter.alsPdfA2b(html);

        Verfuegung verfuegung = verfuegungen.speichere(Verfuegung.neu(gesuch.id(), entscheid, Instant.now(clock)));
        signiereUndVersende(verfuegung, pdf);
        return verfuegung;
    }

    /**
     * Signiert das PDF mit dem Amtssiegel. Der {@link SignaturClient} schickt nur den Hashwert an den
     * Signaturdienst und bettet die zurückgegebene Signatur mit Zeitstempel ein; das Dokument verlässt das Backend
     * nicht.
     */
    void signiereUndVersende(Verfuegung verfuegung, byte[] pdf) {
        try {
            byte[] signiert = signaturClient.signiere(pdf);
            String ablageSchluessel = ablage.legeAb(verfuegung.dateiname(), signiert);
            verfuegung.signiert(ablageSchluessel, Instant.now(clock));
            verfuegungen.speichere(verfuegung);
            versand.versende(verfuegung);
        } catch (SignaturNichtVerfuegbarException e) {
            log.warn("Signaturdienst nicht verfügbar, Verfügung {} bleibt ausstehend", verfuegung.id());
            verfuegung.signaturAusstehend(pdf);
            verfuegungen.speichere(verfuegung);
        }
    }

    private static Vorlage vorlageFuer(Entscheid entscheid) {
        return switch (entscheid.art()) {
            case BEWILLIGUNG -> entscheid.istJahresbewilligung() ? Vorlage.JAHRESBEWILLIGUNG_MARKT : Vorlage.BEWILLIGUNG;
            case ABLEHNUNG -> Vorlage.ABLEHNUNG;
        };
    }

    private static Locale sprache(Gesuch gesuch) {
        return gesuch.korrespondenzsprache().locale();
    }
}
