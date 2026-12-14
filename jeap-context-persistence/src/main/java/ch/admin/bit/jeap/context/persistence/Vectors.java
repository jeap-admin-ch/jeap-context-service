package ch.admin.bit.jeap.context.persistence;

/**
 * Writes a vector as a pgvector literal ({@code [0.1,0.2,...]}), passed as text and cast with {@code ::vector}.
 */
public final class Vectors {

    private Vectors() {
    }

    public static String toLiteral(float[] vector) {
        StringBuilder literal = new StringBuilder(vector.length * 12).append('[');
        for (int i = 0; i < vector.length; i++) {
            if (i > 0) {
                literal.append(',');
            }
            literal.append(vector[i]);
        }
        return literal.append(']').toString();
    }
}
