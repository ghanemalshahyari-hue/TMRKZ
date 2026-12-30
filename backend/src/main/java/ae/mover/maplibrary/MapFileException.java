package ae.mover.maplibrary;

/** A file that cannot become a map, with the reason in the words the person reads. */
class MapFileException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    /** What the person can still say about the file so that it works: SRS (its coordinate system), CORNERS (its place), or null. */
    final String needs;

    MapFileException(String message) {
        this(message, null);
    }

    MapFileException(String message, String needs) {
        super(message);
        this.needs = needs;
    }
}
