package hd2lab.io;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Minimal TSV/CSV reader for the lab's data files.
 *
 * <p>The experiment deliberately has no third-party dependency (not even a JSON library), because
 * the whole point is that a benchmark result can be reproduced by running one script on a machine
 * that has nothing but a JDK. The upstream pipeline writes {@code .tsv}; this reads it.
 */
public final class Tsv {

    private Tsv() {
    }

    /** Reads all data rows: comments (#), blanks and an optional header row are skipped. */
    public static List<String[]> readRows(Path file, boolean skipHeader) throws IOException {
        if (!Files.exists(file)) {
            throw new IOException("missing data file: " + file);
        }
        return rowsFromLines(Files.readAllLines(file, StandardCharsets.UTF_8), skipHeader);
    }

    /**
     * The same rows, from a stream - a file packaged inside a jar has no {@link Path} to open.
     *
     * <p>{@code label} is used only in error messages. Callers that read a resource pass something like
     * {@code Path.of("<jar:hd2lab/leg_chain.tsv>")}: it is a description, never opened. That is
     * deliberate - the client needs the SAME validated loader the offline tests use, and teaching the
     * loader a second input type was cheaper (and much safer) than a second parser.
     */
    public static List<String[]> readRows(java.io.InputStream in, Path label) throws IOException {
        try (java.io.BufferedReader reader = new java.io.BufferedReader(
                new java.io.InputStreamReader(in, StandardCharsets.UTF_8))) {
            List<String> lines = new ArrayList<>();
            String line;
            while ((line = reader.readLine()) != null) {
                lines.add(line);
            }
            return rowsFromLines(lines, false);
        }
    }

    private static List<String[]> rowsFromLines(List<String> lines, boolean skipHeader) {
        List<String[]> rows = new ArrayList<>();
        boolean first = true;
        for (String line : lines) {
            String trimmed = line.strip();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            if (first && skipHeader) {
                first = false;
                continue;
            }
            first = false;
            rows.add(trimmed.split("\t"));
        }
        return rows;
    }

    public static double parseDouble(String[] row, int index, Path file, int lineHint) {
        try {
            return Double.parseDouble(row[index].strip());
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("bad number in " + file + " column " + index
                    + " (row " + lineHint + "): '" + row[index] + "'", ex);
        }
    }

    public static int parseInt(String[] row, int index, Path file) {
        try {
            return Integer.parseInt(row[index].strip());
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("bad integer in " + file + " column " + index
                    + ": '" + row[index] + "'", ex);
        }
    }

    /** Exact column count, so a silently truncated row cannot become a zero-sized collider. */
    public static void requireColumns(String[] row, int expected, Path file, int line) {
        if (row.length != expected) {
            throw new IllegalArgumentException(file + " row " + line + ": expected " + expected
                    + " columns, found " + row.length);
        }
    }
}
