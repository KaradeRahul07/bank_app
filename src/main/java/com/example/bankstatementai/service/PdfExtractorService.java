package com.example.bankstatementai.service;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;

@Service
public class PdfExtractorService {

    // REGEX: Looks for lines starting with dates like "01/01", "2023-01-01", "Jan
    // 01", "15-Jan"
    private static final Pattern DATE_START_PATTERN = Pattern.compile(
            "^(\\d{1,2}[/.\\-]\\d{1,2}|\\d{4}[/.\\-]\\d{1,2}[/.\\-]\\d{1,2}|[A-Za-z]{3}\\s\\d{1,2}).*");

    private static final Pattern PAGE_FOOTER_PATTERN = Pattern.compile(
            "^Page\\s+\\d+(\\s+of\\s+\\d+)?\\s*$", Pattern.CASE_INSENSITIVE);

    private static final Pattern STATEMENT_PERIOD_PATTERN = Pattern.compile(
            "^Statement\\s+Period\\s*[:\\-].*", Pattern.CASE_INSENSITIVE);

    public List<String> extractPages(MultipartFile file) throws IOException {
        try (PDDocument document = Loader.loadPDF(file.getBytes())) {
            LayoutTextStripper stripper = new LayoutTextStripper();
            stripper.setSortByPosition(true);

            List<String> rawPages = stripper.extractPageTexts(document);
            List<String> cleanedPages = new ArrayList<>();
            for (String rawPage : rawPages) {
                String cleaned = normalizeText(rawPage);
                if (!cleaned.isBlank()) {
                    cleanedPages.add(cleaned);
                }
            }
            return cleanedPages;
        }
    }

    public String extractText(MultipartFile file) throws IOException {
        return String.join("\n\n", extractPages(file));
    }

    private String normalizeText(String text) {
        StringBuilder cleanedText = new StringBuilder();
        String[] lines = text.split("\\r?\\n");

        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }

            // Only drop non-date lines that match standalone page footers or
            // statement-period metadata headers (never drop transaction lines).
            if (!DATE_START_PATTERN.matcher(trimmed).matches()
                    && (PAGE_FOOTER_PATTERN.matcher(trimmed).matches()
                            || STATEMENT_PERIOD_PATTERN.matcher(trimmed).matches())) {
                continue;
            }

            // Preserve line breaks and horizontal column spacing so columns
            // (e.g., Withdrawals vs Deposits) stay aligned for the LLM.
            cleanedText.append(line.stripTrailing()).append('\n');
        }
        return cleanedText.toString().stripTrailing();
    }

    /**
     * Extracts PDF text using compact ' | ' column separators instead of long runs of
     * padding spaces, keeping empty Deposit/Withdrawal columns visible with far fewer tokens.
     */
    private static class LayoutTextStripper extends PDFTextStripper {
        private static final float LINE_Y_TOLERANCE = 2.5f;
        private static final float TARGET_CHARS_PER_PAGE = 130f;

        private final List<String> pageTexts = new ArrayList<>();
        private final List<TextPosition> pagePositions = new ArrayList<>();
        private float currentPageWidth = 595f;
        private List<ColumnRange> activeColumns = List.of();

        LayoutTextStripper() throws IOException {
            super();
        }

        @Override
        protected void startPage(PDPage page) throws IOException {
            pagePositions.clear();
            if (page.getCropBox() != null) {
                currentPageWidth = page.getCropBox().getWidth();
            } else if (page.getMediaBox() != null) {
                currentPageWidth = page.getMediaBox().getWidth();
            } else {
                currentPageWidth = 595f;
            }
            super.startPage(page);
        }

        @Override
        protected void writeString(String text, List<TextPosition> textPositions) throws IOException {
            if (textPositions != null) {
                pagePositions.addAll(textPositions);
            }
        }

        @Override
        protected void writeLineSeparator() throws IOException {
            // Line breaks are reconstructed in endPage() from Y coordinates.
        }

        @Override
        protected void endPage(PDPage page) throws IOException {
            pagePositions.sort(Comparator
                    .comparingDouble(TextPosition::getYDirAdj)
                    .thenComparingDouble(TextPosition::getXDirAdj));

            List<List<TextPosition>> lines = new ArrayList<>();
            List<TextPosition> currentLine = new ArrayList<>();
            float lineAnchorY = Float.NaN;

            for (TextPosition tp : pagePositions) {
                String unicode = tp.getUnicode();
                if (unicode == null || unicode.isEmpty()) {
                    continue;
                }
                float y = tp.getYDirAdj();
                if (Float.isNaN(lineAnchorY) || Math.abs(y - lineAnchorY) <= LINE_Y_TOLERANCE) {
                    currentLine.add(tp);
                    if (Float.isNaN(lineAnchorY)) {
                        lineAnchorY = y;
                    }
                } else {
                    lines.add(currentLine);
                    currentLine = new ArrayList<>();
                    currentLine.add(tp);
                    lineAnchorY = y;
                }
            }
            if (!currentLine.isEmpty()) {
                lines.add(currentLine);
            }

            float charWidth = Math.max(currentPageWidth / TARGET_CHARS_PER_PAGE, 3.5f);
            StringBuilder pageOutput = new StringBuilder();

            for (List<TextPosition> line : lines) {
                List<Segment> segments = buildSegments(line, charWidth);
                if (segments.isEmpty()) {
                    continue;
                }

                String joinedPlain = joinSegments(segments);
                if (isTableHeader(segments, joinedPlain)) {
                    activeColumns = buildColumnRanges(segments);
                    pageOutput.append(joinedPlain).append('\n');
                    continue;
                }

                if (!activeColumns.isEmpty() && segments.size() >= 2 && looksLikeTableRow(segments)) {
                    pageOutput.append(formatWithColumns(segments, activeColumns)).append('\n');
                } else {
                    pageOutput.append(joinedPlain).append('\n');
                }
            }

            if (!pageOutput.isEmpty()) {
                pageTexts.add(pageOutput.toString());
            }
            pagePositions.clear();
            super.endPage(page);
        }

        private List<Segment> buildSegments(List<TextPosition> line, float charWidth) {
            line.sort(Comparator.comparingDouble(TextPosition::getXDirAdj));
            List<Segment> segments = new ArrayList<>();

            StringBuilder text = new StringBuilder();
            float segStartX = 0f;
            float prevEndX = 0f;

            for (TextPosition tp : line) {
                String ch = tp.getUnicode();
                if (text.isEmpty() && ch.trim().isEmpty()) {
                    continue;
                }

                float x = tp.getXDirAdj();
                float endX = x + tp.getWidthDirAdj();

                if (text.isEmpty()) {
                    segStartX = x;
                } else {
                    float gap = x - prevEndX;
                    if (gap > charWidth * 1.5f) {
                        String val = text.toString().trim();
                        if (!val.isEmpty()) {
                            segments.add(new Segment(val, segStartX, prevEndX));
                        }
                        text.setLength(0);
                        if (ch.trim().isEmpty()) {
                            continue;
                        }
                        segStartX = x;
                    } else if (gap > Math.max(tp.getWidthOfSpace() * 0.3f, 1.0f)
                            && text.charAt(text.length() - 1) != ' ') {
                        text.append(' ');
                    }
                }

                if (!" ".equals(ch) || (!text.isEmpty() && text.charAt(text.length() - 1) != ' ')) {
                    text.append(ch);
                }
                prevEndX = Math.max(prevEndX, endX);
            }

            String val = text.toString().trim();
            if (!val.isEmpty()) {
                segments.add(new Segment(val, segStartX, prevEndX));
            }
            return segments;
        }

        private boolean isTableHeader(List<Segment> segments, String joinedPlain) {
            if (segments.size() < 3) {
                return false;
            }
            String first = segments.get(0).text();
            if (DATE_START_PATTERN.matcher(first).matches()) {
                return false;
            }
            String lower = joinedPlain.toLowerCase();
            return lower.contains("date")
                    && (lower.contains("balance")
                            || lower.contains("deposit")
                            || lower.contains("withdrawal")
                            || lower.contains("debit")
                            || lower.contains("credit"));
        }

        private boolean looksLikeTableRow(List<Segment> segments) {
            if (DATE_START_PATTERN.matcher(segments.get(0).text()).matches()) {
                return true;
            }
            // Also align wrapped continuation lines or amount-only lines under their columns
            Segment last = segments.get(segments.size() - 1);
            return last.text().matches(".*\\d+\\.\\d{2}.*");
        }

        private List<ColumnRange> buildColumnRanges(List<Segment> headerSegments) {
            List<ColumnRange> ranges = new ArrayList<>(headerSegments.size());
            for (int i = 0; i < headerSegments.size(); i++) {
                float leftBound = (i == 0)
                        ? Float.NEGATIVE_INFINITY
                        : (headerSegments.get(i - 1).endX() + headerSegments.get(i).startX()) / 2f;
                float rightBound = (i == headerSegments.size() - 1)
                        ? Float.POSITIVE_INFINITY
                        : (headerSegments.get(i).endX() + headerSegments.get(i + 1).startX()) / 2f;
                ranges.add(new ColumnRange(leftBound, rightBound));
            }
            return ranges;
        }

        private String formatWithColumns(List<Segment> segments, List<ColumnRange> columns) {
            String[] cells = new String[columns.size()];
            for (int i = 0; i < cells.length; i++) {
                cells[i] = "";
            }

            for (Segment seg : segments) {
                int colIdx = findBestColumn(seg, columns);
                cells[colIdx] = cells[colIdx].isEmpty() ? seg.text() : cells[colIdx] + " " + seg.text();
            }

            // Trim trailing empty cells only; keep leading/middle empty cells to preserve column index
            int lastNonEmpty = cells.length - 1;
            while (lastNonEmpty > 0 && cells[lastNonEmpty].isEmpty()) {
                lastNonEmpty--;
            }

            StringBuilder row = new StringBuilder();
            for (int i = 0; i <= lastNonEmpty; i++) {
                if (i > 0) {
                    row.append(" | ");
                }
                row.append(cells[i]);
            }
            return row.toString();
        }

        private int findBestColumn(Segment seg, List<ColumnRange> columns) {
            int bestIdx = 0;
            float bestOverlap = -1f;
            float segCenter = (seg.startX() + seg.endX()) / 2f;

            for (int i = 0; i < columns.size(); i++) {
                ColumnRange col = columns.get(i);
                float left = Math.max(seg.startX(), col.leftBound());
                float right = Math.min(seg.endX(), col.rightBound());
                float overlap = right - left;
                if (overlap > bestOverlap) {
                    bestOverlap = overlap;
                    bestIdx = i;
                }
            }
            if (bestOverlap > 0f) {
                return bestIdx;
            }
            for (int i = 0; i < columns.size(); i++) {
                ColumnRange col = columns.get(i);
                if (segCenter >= col.leftBound() && segCenter < col.rightBound()) {
                    return i;
                }
            }
            return columns.size() - 1;
        }

        private String joinSegments(List<Segment> segments) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < segments.size(); i++) {
                if (i > 0) {
                    sb.append(" | ");
                }
                sb.append(segments.get(i).text());
            }
            return sb.toString();
        }

        private record Segment(String text, float startX, float endX) {
        }

        private record ColumnRange(float leftBound, float rightBound) {
        }

        public List<String> extractPageTexts(PDDocument doc) throws IOException {
            pageTexts.clear();
            activeColumns = List.of();
            super.getText(doc);
            return new ArrayList<>(pageTexts);
        }

        @Override
        public String getText(PDDocument doc) throws IOException {
            return String.join("\n\n", extractPageTexts(doc));
        }
    }
}