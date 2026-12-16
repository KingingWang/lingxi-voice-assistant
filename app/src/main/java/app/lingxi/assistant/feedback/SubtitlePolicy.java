package app.lingxi.assistant.feedback;

import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Display-only pagination and reading-time policy. It never splits one TTS request. */
public final class SubtitlePolicy {
    public static final long MAX_TOTAL_MS = 60_000L;
    public static final long MIN_PAGE_MS = 3_000L;
    public static final long LAST_PAGE_EXTRA_MS = 2_000L;
    public static final String LONG_NOTICE = "内容较长，可再叫我说一遍";
    private static final Pattern VALUE = Pattern.compile(
            "[+−-]?\\d+(?:[:：.]\\d+)*(?:℃|°[CF]|%|％|度)?");

    public interface LineMeasurer {
        int lineCount(String text, int widthPx);
    }

    public static final class Page {
        public final String text;
        public final long durationMs;

        Page(String text, long durationMs) {
            this.text = text;
            this.durationMs = durationMs;
        }
    }

    private SubtitlePolicy() { }

    public static List<Page> paginate(String text, int widthPx, int maxLines,
                                      boolean extended, LineMeasurer measurer) {
        if (text == null || text.trim().isEmpty() || widthPx <= 0 || maxLines <= 0) {
            return Collections.emptyList();
        }
        List<String> units = units(text.trim());
        List<String> pages = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (String unit : units) {
            String candidate = current.length() == 0 ? unit : current + unit;
            if (measurer.lineCount(candidate, widthPx) <= maxLines) {
                current.setLength(0);
                current.append(candidate);
                continue;
            }
            if (current.length() > 0) {
                pages.add(current.toString());
                current.setLength(0);
            }
            if (measurer.lineCount(unit, widthPx) <= maxLines) {
                current.append(unit);
            } else {
                pages.addAll(splitLongUnit(unit, widthPx, maxLines, measurer));
            }
        }
        if (current.length() > 0) {
            pages.add(current.toString());
        }
        return applyBudget(pages, extended);
    }

    /** Exact duration of one already-paginated page. */
    public static long pageDuration(String text, boolean last, boolean extended) {
        int characters = 0;
        int pauses = 0;
        for (int offset = 0; offset < text.length(); ) {
            int codePoint = text.codePointAt(offset);
            offset += Character.charCount(codePoint);
            if (Character.isWhitespace(codePoint)) continue;
            if (isPause(codePoint)) {
                pauses++;
            } else if (!isPunctuation(codePoint)) {
                characters++;
            }
        }
        long duration = Math.max(MIN_PAGE_MS, 220L * characters + 250L * pauses);
        if (extended) {
            duration = Math.round(duration * 1.35d);
        }
        return duration + (last ? LAST_PAGE_EXTRA_MS : 0L);
    }

    private static List<Page> applyBudget(List<String> pages, boolean extended) {
        if (pages.isEmpty()) {
            return Collections.emptyList();
        }
        List<Long> durations = new ArrayList<>();
        long total = 0L;
        for (int index = 0; index < pages.size(); index++) {
            long duration = pageDuration(pages.get(index), index == pages.size() - 1, extended);
            durations.add(duration);
            total += duration;
        }
        if (total <= MAX_TOTAL_MS) {
            return pages(pages, durations);
        }

        // Keep the final 2s remainder and compress only the part above each 3s minimum.
        long minimum = MIN_PAGE_MS * pages.size() + LAST_PAGE_EXTRA_MS;
        if (minimum > MAX_TOTAL_MS) {
            int fitting = Math.max(1, (int) ((MAX_TOTAL_MS - LAST_PAGE_EXTRA_MS) / MIN_PAGE_MS));
            List<String> visible = new ArrayList<>(pages.subList(0, Math.min(fitting, pages.size())));
            List<Long> visibleDurations = new ArrayList<>();
            for (int index = 0; index < visible.size(); index++) {
                visibleDurations.add(MIN_PAGE_MS + (index == visible.size() - 1
                        ? LAST_PAGE_EXTRA_MS : 0L));
            }
            if (visible.size() < pages.size()) {
                int last = visible.size() - 1;
                // Reserve a separate page rather than clipping the notice below a full page.
                visible.set(last, LONG_NOTICE);
            }
            return pages(visible, visibleDurations);
        }
        long compressible = 0L;
        for (int index = 0; index < durations.size(); index++) {
            long floor = MIN_PAGE_MS + (index == durations.size() - 1
                    ? LAST_PAGE_EXTRA_MS : 0L);
            compressible += Math.max(0L, durations.get(index) - floor);
        }
        long available = MAX_TOTAL_MS - minimum;
        for (int index = 0; index < durations.size(); index++) {
            long floor = MIN_PAGE_MS + (index == durations.size() - 1
                    ? LAST_PAGE_EXTRA_MS : 0L);
            long extra = Math.max(0L, durations.get(index) - floor);
            // Round down so independent rounding never exceeds the hard deadline.
            long kept = compressible == 0L ? 0L : extra * available / compressible;
            durations.set(index, floor + kept);
        }
        return pages(pages, durations);
    }

    private static List<Page> pages(List<String> texts, List<Long> durations) {
        List<Page> result = new ArrayList<>();
        for (int index = 0; index < texts.size(); index++) {
            result.add(new Page(texts.get(index), durations.get(index)));
        }
        return result;
    }

    private static List<String> splitLongUnit(String unit, int widthPx, int maxLines,
                                              LineMeasurer measurer) {
        List<String> result = new ArrayList<>();
        BreakIterator boundaries = BreakIterator.getCharacterInstance(Locale.ROOT);
        boundaries.setText(unit);
        Matcher values = VALUE.matcher(unit);
        boolean hasValue = values.find();
        boolean keepWhole = hasValue && measurer.lineCount(values.group(), widthPx) <= maxLines;
        List<Integer> offsets = new ArrayList<>();
        for (int offset = boundaries.first(); offset != BreakIterator.DONE;
             offset = boundaries.next()) {
            while (hasValue && offset >= values.end()) {
                hasValue = values.find();
                keepWhole = hasValue && measurer.lineCount(values.group(), widthPx) <= maxLines;
            }
            if (keepWhole && offset > values.start()) continue;
            offsets.add(offset);
        }
        if (offsets.isEmpty() || offsets.get(offsets.size() - 1) != unit.length()) {
            offsets.add(unit.length());
        }
        int startIndex = 0;
        while (startIndex < offsets.size() - 1) {
            // StaticLayout is expensive on a TV. Search for the last fitting boundary.
            int fittingIndex = startIndex + 1;
            int limit = offsets.size() - 1;
            while (fittingIndex < limit) {
                int mid = (fittingIndex + limit + 1) / 2;
                String candidate = unit.substring(offsets.get(startIndex), offsets.get(mid));
                if (measurer.lineCount(candidate, widthPx) <= maxLines) fittingIndex = mid;
                else limit = mid - 1;
            }
            result.add(unit.substring(offsets.get(startIndex), offsets.get(fittingIndex)));
            startIndex = fittingIndex;
        }
        return result;
    }

    private static List<String> units(String text) {
        List<String> units = new ArrayList<>();
        StringBuilder unit = new StringBuilder();
        for (int offset = 0; offset < text.length(); ) {
            int codePoint = text.codePointAt(offset);
            int nextOffset = offset + Character.charCount(codePoint);
            unit.appendCodePoint(codePoint);
            boolean boundary = isStrongPause(codePoint)
                    || (isSecondaryPause(codePoint) && !betweenDigits(text, offset, nextOffset))
                    || Character.isWhitespace(codePoint);
            if (boundary) {
                units.add(unit.toString());
                unit.setLength(0);
            }
            offset = nextOffset;
        }
        if (unit.length() > 0) {
            units.add(unit.toString());
        }
        return units;
    }

    private static boolean betweenDigits(String text, int start, int end) {
        if (start <= 0 || end >= text.length()) return false;
        return Character.isDigit(text.codePointBefore(start))
                && Character.isDigit(text.codePointAt(end));
    }

    private static boolean isStrongPause(int codePoint) {
        return codePoint == '。' || codePoint == '！' || codePoint == '？'
                || codePoint == '；' || codePoint == '!' || codePoint == '?'
                || codePoint == ';';
    }

    private static boolean isSecondaryPause(int codePoint) {
        return codePoint == '，' || codePoint == '、' || codePoint == '：'
                || codePoint == ',' || codePoint == ':';
    }

    private static boolean isPause(int codePoint) {
        return isStrongPause(codePoint) || isSecondaryPause(codePoint);
    }

    private static boolean isPunctuation(int codePoint) {
        int type = Character.getType(codePoint);
        return type == Character.CONNECTOR_PUNCTUATION || type == Character.DASH_PUNCTUATION
                || type == Character.START_PUNCTUATION || type == Character.END_PUNCTUATION
                || type == Character.INITIAL_QUOTE_PUNCTUATION
                || type == Character.FINAL_QUOTE_PUNCTUATION
                || type == Character.OTHER_PUNCTUATION;
    }
}
