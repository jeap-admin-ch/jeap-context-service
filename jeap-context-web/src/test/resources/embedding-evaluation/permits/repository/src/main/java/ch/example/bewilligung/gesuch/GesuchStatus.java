package ch.example.bewilligung.gesuch;

import java.util.EnumSet;
import java.util.Set;

/**
 * Status eines Gesuchs und die erlaubten Übergänge zwischen ihnen.
 * <p>
 * Ein Entwurf im Portal hat noch keinen Status; ein Gesuch entsteht erst mit dem Einreichen und beginnt in
 * {@link #EINGEREICHT}. Die Endstatus {@link #BEWILLIGT}, {@link #ABGELEHNT} und {@link #ZURUECKGEZOGEN} lassen
 * sich nicht mehr verlassen: sie entsprechen einer versandten Verfügung oder einem dokumentierten Rückzug.
 * Eine Korrektur geht über eine berichtigte Verfügung, ein neuer Anlauf über ein neues Gesuch.
 */
public enum GesuchStatus {

    /** Eingegangen, noch niemandem zugewiesen. */
    EINGEREICHT(false, false),

    /** Eine Person der Sachbearbeitung prüft das Gesuch. */
    IN_PRUEFUNG(false, false),

    /** Es fehlen Angaben; das Gesuch wartet auf die Antwort der Gesuchstellenden. */
    RUECKFRAGE(false, true),

    /** Die positive Verfügung ist signiert und versandt. */
    BEWILLIGT(true, false),

    /** Die negative Verfügung ist signiert und versandt. */
    ABGELEHNT(true, true),

    /** Zurückgezogen durch die Gesuchstellenden oder abgeschrieben nach unbeantworteter Rückfrage. */
    ZURUECKGEZOGEN(true, true);

    private final boolean endstatus;
    private final boolean begruendungPflicht;

    GesuchStatus(boolean endstatus, boolean begruendungPflicht) {
        this.endstatus = endstatus;
        this.begruendungPflicht = begruendungPflicht;
    }

    /**
     * Die Status, in die ein Gesuch aus diesem Status wechseln darf.
     */
    public Set<GesuchStatus> erlaubteNachfolger() {
        return switch (this) {
            case EINGEREICHT -> EnumSet.of(IN_PRUEFUNG, ZURUECKGEZOGEN);
            // Entscheiden nur aus der Prüfung, damit klar ist, wer das Gesuch geprüft hat
            case IN_PRUEFUNG -> EnumSet.of(RUECKFRAGE, BEWILLIGT, ABGELEHNT, ZURUECKGEZOGEN);
            // Während einer Rückfrage wird nicht entschieden; zuerst «Rückfrage beenden»
            case RUECKFRAGE -> EnumSet.of(IN_PRUEFUNG, ZURUECKGEZOGEN);
            case BEWILLIGT, ABGELEHNT, ZURUECKGEZOGEN -> EnumSet.noneOf(GesuchStatus.class);
        };
    }

    public boolean darfWechselnNach(GesuchStatus neuerStatus) {
        return erlaubteNachfolger().contains(neuerStatus);
    }

    /**
     * Prüft einen Übergang und wirft eine Exception, wenn er nicht erlaubt ist oder die Begründung fehlt.
     *
     * @param neuerStatus der gewünschte Status
     * @param begruendung die Begründung für die Statushistorie, darf bei manchen Status leer sein
     * @throws UnzulaessigerStatuswechselException wenn der Übergang nicht erlaubt ist
     */
    public void pruefeWechselNach(GesuchStatus neuerStatus, String begruendung) {
        if (!darfWechselnNach(neuerStatus)) {
            throw new UnzulaessigerStatuswechselException(this, neuerStatus,
                    endstatus ? "Endstatus kann nicht verlassen werden" : "Übergang nicht vorgesehen");
        }
        if (neuerStatus.begruendungPflicht && (begruendung == null || begruendung.isBlank())) {
            throw new UnzulaessigerStatuswechselException(this, neuerStatus, "Begründung fehlt");
        }
    }

    public boolean istEndstatus() {
        return endstatus;
    }

    /**
     * Offen sind alle Status, die noch keinen Abschluss bedeuten. Der Filter «offen» der Suche verwendet diese Menge.
     */
    public static Set<GesuchStatus> offene() {
        EnumSet<GesuchStatus> offen = EnumSet.noneOf(GesuchStatus.class);
        for (GesuchStatus status : values()) {
            if (!status.endstatus) {
                offen.add(status);
            }
        }
        return offen;
    }

    /**
     * Ob die Fristenüberwachung für ein Gesuch in diesem Status Fristen prüfen muss.
     */
    public boolean hatLaufendeFrist() {
        return this == RUECKFRAGE;
    }
}
