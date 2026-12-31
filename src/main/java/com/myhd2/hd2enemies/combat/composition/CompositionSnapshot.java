package com.myhd2.hd2enemies.combat.composition;

import java.util.Collection;
import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;

/** Immutable, validated input snapshot. A planner call never observes a partial reload. */
public final class CompositionSnapshot {
    private final Map<String, SpeciesSpawnProfile> species;
    private final Map<Integer, DifficultyProfile> difficulties;
    private final Map<String, EncounterProfile> encounters;

    CompositionSnapshot(Map<String, SpeciesSpawnProfile> species,
                        Map<Integer, DifficultyProfile> difficulties,
                        Map<String, EncounterProfile> encounters) {
        this.species = Collections.unmodifiableMap(new TreeMap<>(species));
        this.difficulties = Collections.unmodifiableMap(new TreeMap<>(difficulties));
        this.encounters = Collections.unmodifiableMap(new TreeMap<>(encounters));
    }

    public static CompositionSnapshot empty() {
        return new CompositionSnapshot(Map.of(), Map.of(), Map.of());
    }

    public Collection<SpeciesSpawnProfile> species() {
        return species.values();
    }

    public Collection<DifficultyProfile> difficulties() {
        return difficulties.values();
    }

    public Collection<EncounterProfile> encounters() {
        return encounters.values();
    }

    public SpeciesSpawnProfile species(String id) {
        return species.get(id);
    }

    public DifficultyProfile difficulty(int id) {
        return difficulties.get(id);
    }

    public EncounterProfile encounter(String id) {
        return encounters.get(id);
    }

    public Map<String, SpeciesSpawnProfile> speciesById() {
        return species;
    }

    public Map<Integer, DifficultyProfile> difficultiesById() {
        return difficulties;
    }

    public Map<String, EncounterProfile> encountersById() {
        return encounters;
    }
}
