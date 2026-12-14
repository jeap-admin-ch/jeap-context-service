package ch.admin.bit.jeap.context.domain.port;

/**
 * A reference as a lookup returns it: with the text of its line.
 */
public record ReferenceHit(StoredReference reference, String lineText) {
}
