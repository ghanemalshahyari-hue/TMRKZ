package ae.mover.files;

import java.util.ArrayList;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** One proposed place of a file (ADR-147): what was read, what it was matched to, and what the person decided. Kept as JSON. */
@JsonIgnoreProperties(ignoreUnknown = true)
public class Row {

    public static final String MAIN = "MAIN", SUB = "SUB", PRIMARY = "DEPLOY_PRIMARY", ALTERNATIVE = "DEPLOY_ALTERNATIVE";

    public String ref;
    /** OPEN, SAVED or EXCLUDED. */
    public String state = "OPEN";
    public String type = MAIN;
    public String name = "";
    public String siteKind = "";
    /** The upper site as the file calls it; then the row or the registered site it was matched to. */
    public String parentText;
    public String parentRef;
    public String parentSiteId;
    public String parentName;
    public List<Unit> units = new ArrayList<>();
    public List<Spot> points = new ArrayList<>();
    /** POINT, POLYGON (the points in order), RECT ({@code width} × {@code length} metres) or CIRCLE ({@code radius} metres) around the first point. */
    public String shape = "POINT";
    public Double width;
    public Double length;
    public Double radius;
    /** The person chose this row's own shape: the choice made for all points at once leaves it. */
    public boolean shapeSet;
    public String notes;
    public String file;
    public String fileId;
    /** Other files holding the same place at the same position. */
    public List<String> also = new ArrayList<>();
    public String page;
    /** The words of the file this row came from. */
    public String evidence;
    public boolean fromPicture;
    /** The person looked at a row read from a picture. */
    public boolean checked;
    /** Changed by the person, by hand or in conversation: reading a file again does not replace it. */
    public boolean touched;
    public List<String> doubts = new ArrayList<>();
    public String siteId;
    public String siteCode;

    /** {@code under}: the unit above it, to tell two of the same name apart. */
    public record Option(String id, String name, String under) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Unit {
        /** As the file writes it; null when the person chose it. */
        public String text;
        public String id;
        public String name;
        public List<Option> options = new ArrayList<>();
        /** Searched for already, whatever came of it. */
        public boolean looked;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Spot {
        public String raw;
        public Double lat;
        public Double lng;
        public String kind;
        /** {@link Coordinates.Problem}, or UNREAD: the words were not understood as a coordinate. */
        public String problem;
        public Double altLat;
        public Double altLng;
        /** FILE, PICTURE or PERSON. */
        public String by;

        static Spot of(Coordinates.Hit h, String by) {
            Spot s = new Spot();
            s.raw = h.raw();
            s.lat = Double.isNaN(h.lat()) ? null : h.lat();
            s.lng = Double.isNaN(h.lng()) ? null : h.lng();
            s.kind = h.kind();
            s.problem = h.problem() == null ? null : h.problem().name();
            if (h.alternative() != null) {
                s.altLat = h.alternative().lat();
                s.altLng = h.alternative().lng();
            }
            s.by = by;
            return s;
        }

        /** What someone or a picture gives as a coordinate; what is not understood is kept as written and stops the row. */
        static Spot read(String raw, String by) {
            Coordinates.Hit h = Coordinates.one(raw);
            if (h != null) {
                Spot s = of(h, by);
                s.raw = raw.strip();
                return s;
            }
            Spot s = new Spot();
            s.raw = raw.strip();
            s.problem = "UNREAD";
            s.by = by;
            return s;
        }

        boolean sound() {
            return problem == null && lat != null && lng != null;
        }
    }

    boolean site() {
        return MAIN.equals(type) || SUB.equals(type);
    }
}
