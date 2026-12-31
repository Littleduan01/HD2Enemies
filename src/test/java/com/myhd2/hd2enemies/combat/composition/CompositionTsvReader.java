package com.myhd2.hd2enemies.combat.composition;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Reads the TSV that {@code tools/sim_composition.py} renders from the authoritative JSON.
 *
 * <p>Extracted so that the composition sweep and the encounter sweep read the
 * same bytes through the same parser. A second parser would be a second interpretation of the
 * profile format, and "the two harnesses disagree about what the data says" is a failure mode
 * that costs an afternoon to find.
 *
 * <p>Deliberately build-free: no Minecraft types, no Gson, just the subset of the format the
 * two simulations need.
 */
public final class CompositionTsvReader {

    private CompositionTsvReader() {
    }

    /** @throws IllegalArgumentException when the TSV contains an unknown record kind */
    public static CompositionSnapshot read(Path path) throws Exception {
        List<SpeciesSpawnProfile> species = new ArrayList<>();
        List<DifficultyProfile> difficulties = new ArrayList<>();
        List<EncounterProfile> encounters = new ArrayList<>();
        for (String line : Files.readAllLines(path, StandardCharsets.UTF_8)) {
            if (line.isBlank()) {
                continue;
            }
            String[] fields = line.split("\\t", -1);
            switch (fields[0]) {
                case "S" -> species.add(new SpeciesSpawnProfile(fields[1], integer(fields[2]),
                        decimal(fields[3]), integer(fields[4]), integer(fields[5]),
                        integer(fields[6]), integer(fields[7]), SpawnRole.parse(fields[8]),
                        stringSet(fields[9])));
                case "D" -> difficulties.add(new DifficultyProfile(integer(fields[1]),
                        decimal(fields[2]), integer(fields[3]), integer(fields[4]),
                        integer(fields[5]), integer(fields[6]),
                        // Appended at the END of the record rather than in its natural place
                        // next to maxHeavyPerGroup, so that adding it did not renumber every
                        // field of every existing row.
                        integer(fields[10]), roles(fields[7]),
                        roleWeights(fields[8]), doubleMap(fields[9])));
                case "E" -> encounters.add(new EncounterProfile(fields[1], decimal(fields[2]),
                        integer(fields[3]), integer(fields[4]), roleWeights(fields[5]),
                        doubleMap(fields[6]), stringSet(fields[7]), stringSet(fields[8])));
                default -> throw new IllegalArgumentException("unknown TSV record " + fields[0]);
            }
        }
        return CompositionSnapshotValidator.validateAndCreate(species, difficulties, encounters);
    }

    private static int integer(String value) {
        return Integer.parseInt(value);
    }

    private static double decimal(String value) {
        return Double.parseDouble(value);
    }

    private static Set<String> stringSet(String value) {
        Set<String> out = new HashSet<>();
        if (!value.isEmpty()) {
            java.util.Collections.addAll(out, value.split("\\|", -1));
        }
        return out;
    }

    private static Set<SpawnRole> roles(String value) {
        Set<SpawnRole> out = new HashSet<>();
        if (!value.isEmpty()) {
            for (String role : value.split("\\|", -1)) {
                out.add(SpawnRole.parse(role));
            }
        }
        return out;
    }

    private static Map<SpawnRole, Double> roleWeights(String value) {
        Map<SpawnRole, Double> out = new EnumMap<>(SpawnRole.class);
        for (String row : value.split(";")) {
            if (!row.isEmpty()) {
                String[] pair = row.split("=", 2);
                out.put(SpawnRole.parse(pair[0]), decimal(pair[1]));
            }
        }
        return out;
    }

    private static Map<String, Double> doubleMap(String value) {
        Map<String, Double> out = new HashMap<>();
        for (String row : value.split(";")) {
            if (!row.isEmpty()) {
                String[] pair = row.split("=", 2);
                out.put(pair[0], decimal(pair[1]));
            }
        }
        return out;
    }
}
