package ae.mover.security;

import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * The margin of error between a unit's name in the directory and here (owner, 30 Dec 2026; ADR-160): at most {@value #PERCENT} letters
 * in a hundred, one letter in a word of five or more, the same words in the same order. Numbers, ordinals, directions and short words
 * must be the same: «السابعة» and «الرابعة» differ by one letter and are two units. Used only when no unit has the name as written.
 */
final class NearName {

    static final int PERCENT = 10;

    /** Words one letter away from another unit's (normalized, without «ال»). */
    private static final Set<String> EXACT = Set.of("اول", "اولي", "ثاني", "ثانيه", "ثالث", "ثالثه", "رابع", "رابعه", "خامس", "خامسه", "سادس", "سادسه",
            "سابع", "سابعه", "ثامن", "ثامنه", "تاسع", "تاسعه", "عاشر", "عاشره", "حادي", "حاديه", "عشر", "عشره", "عشرون", "عشرين", "ثلاثون", "ثلاثين",
            "اربعون", "اربعين", "خمسون", "خمسين", "ستون", "ستين", "سبعون", "سبعين", "ثمانون", "ثمانين", "تسعون", "تسعين",
            "شمالي", "شماليه", "جنوبي", "جنوبيه", "شرقي", "شرقيه", "غربي", "غربيه", "عربي", "عربيه", "بري", "بريه", "بحري", "بحريه", "جوي", "جويه");

    private NearName() {
    }

    static boolean near(String a, String b) {
        List<String> x = words(a);
        List<String> y = words(b);
        int letters = Math.max(length(x), length(y));
        if (letters == 0) {
            return false;
        }
        if (String.join("", x).equals(String.join("", y))) {
            return true; // only spaces, dashes or «ال» differ
        }
        if (x.size() != y.size()) {
            return false;
        }
        int wrong = 0;
        for (int i = 0; i < x.size(); i++) {
            String p = x.get(i);
            String q = y.get(i);
            if (p.equals(q)) {
                continue;
            }
            if (Math.min(p.length(), q.length()) < 5 || EXACT.contains(p) || EXACT.contains(q) || numbered(p) || numbered(q) || !oneLetter(p, q)) {
                return false;
            }
            wrong++;
        }
        return wrong * 100 <= letters * PERCENT;
    }

    private static List<String> words(String s) {
        return Stream.of(EmploymentContextResolver.normalizeArabic(s).replaceAll("[^\\p{L}\\p{N}]+", " ").trim().split(" ")).filter(w -> !w.isEmpty())
                .map(w -> w.length() > 4 && w.startsWith("ال") ? w.substring(2) : w).map(NearName::digits).toList();
    }

    /** Arabic-Indic digits as 0-9: the same number. */
    private static String digits(String w) {
        StringBuilder b = new StringBuilder(w.length());
        w.chars().forEach(c -> b.append(Character.isDigit(c) ? (char) ('0' + Character.digit(c, 10)) : (char) c));
        return b.toString();
    }

    private static boolean numbered(String w) {
        return w.chars().anyMatch(Character::isDigit);
    }

    private static int length(List<String> w) {
        return w.stream().mapToInt(String::length).sum();
    }

    /** One letter written otherwise, missing, added, or two neighbours swapped. */
    private static boolean oneLetter(String a, String b) {
        int start = 0;
        int shorter = Math.min(a.length(), b.length());
        while (start < shorter && a.charAt(start) == b.charAt(start)) {
            start++;
        }
        int end = 0;
        while (end < shorter - start && a.charAt(a.length() - 1 - end) == b.charAt(b.length() - 1 - end)) {
            end++;
        }
        String p = a.substring(start, a.length() - end);
        String q = b.substring(start, b.length() - end);
        return p.length() <= 1 && q.length() <= 1
                || p.length() == 2 && q.length() == 2 && p.charAt(0) == q.charAt(1) && p.charAt(1) == q.charAt(0);
    }
}
