package com.huhutalk.core.space;

import com.huhutalk.common.space.SpaceModels.Participation;
import com.huhutalk.common.space.SpaceModels.ParticipationMode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.Set;
import java.util.function.Predicate;

/** World-local author settings, keyed by the server UUID. */
final class SpaceParticipationSettings {
    private SpaceParticipationSettings() {}

    record Timing(int firstSeconds, int intervalSeconds) {
        Timing {
            if (firstSeconds < 0 || firstSeconds > 60 || intervalSeconds < 0 || intervalSeconds > 60)
                throw new IllegalArgumentException("Timing must be between 0 and 60 seconds");
        }
    }

    static final Timing DEFAULT_TIMING = new Timing(4, 2);

    static Timing readTiming(Path world, UUID author) throws IOException {
        var settings = load(world);
        try {
            return new Timing(Integer.parseInt(settings.getProperty("timing.first." + author, "4")),
                    Integer.parseInt(settings.getProperty("timing.interval." + author, "2")));
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Invalid space interaction timing for " + author, invalid);
        }
    }

    static void writeTiming(Path world, UUID author, Timing timing) throws IOException {
        var settings = load(world);
        settings.setProperty("timing.first." + author, Integer.toString(timing.firstSeconds()));
        settings.setProperty("timing.interval." + author, Integer.toString(timing.intervalSeconds()));
        save(world, settings);
    }

    enum RandomLikeScope { ALL, SELECTED }

    record RandomLike(boolean enabled, int probability, int delaySeconds, RandomLikeScope scope) {
        RandomLike(boolean enabled, int probability, int delaySeconds) {
            this(enabled, probability, delaySeconds, RandomLikeScope.ALL);
        }

        boolean includesContact(Participation participation, String maid) {
            return scope == RandomLikeScope.ALL
                    || participation.mode() == ParticipationMode.SELECTED && participation.selected().contains(maid);
        }

        RandomLike {
            if (scope == null || probability < 0 || probability > 100 || delaySeconds < 0 || delaySeconds > 60) {
                throw new IllegalArgumentException("Invalid random like probability or delay");
            }
        }

        boolean includesRoll(int roll) {
            return enabled && roll < probability;
        }
    }

    static final RandomLike DEFAULT_RANDOM_LIKE = new RandomLike(false, 0, 0);

    static RandomLike readRandomLike(Path world, UUID author) throws IOException {
        String value = load(world).getProperty("randomLike." + author);
        if (value == null) return DEFAULT_RANDOM_LIKE;
        try {
            String[] parts = value.split(":", -1);
            if ((parts.length != 3 && parts.length != 4) || !(parts[0].equals("true") || parts[0].equals("false"))) {
                throw new IllegalArgumentException("Invalid random like settings");
            }
            return new RandomLike(Boolean.parseBoolean(parts[0]), Integer.parseInt(parts[1]),
                    Integer.parseInt(parts[2]), parts.length == 3 ? RandomLikeScope.ALL : RandomLikeScope.valueOf(parts[3]));
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Invalid space random like settings for " + author, invalid);
        }
    }

    static void writeRandomLike(Path world, UUID author, RandomLike config) throws IOException {
        var settings = load(world);
        settings.setProperty("randomLike." + author,
                config.enabled() + ":" + config.probability() + ":" + config.delaySeconds() + ":" + config.scope().name());
        save(world, settings);
    }

    private static Path file(Path world) {
        return world.resolve("huhutalk_space/space-participation.properties");
    }

    private static Properties load(Path world) throws IOException {
        var settings = new Properties();
        try (var reader = Files.newBufferedReader(file(world))) {
            settings.load(reader);
        } catch (NoSuchFileException missing) {
            return new Properties();
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Invalid space participation properties", invalid);
        }
        return settings;
    }

    static Participation read(Path world, UUID author) throws IOException {
        String value = load(world).getProperty(author.toString(), ParticipationMode.SMART.name()).strip();
        try {
            String[] parts = value.split(":", 2);
            var mode = ParticipationMode.valueOf(parts[0]);
            if (parts.length == 2 && mode != ParticipationMode.SELECTED) {
                throw new IllegalArgumentException("Unexpected selection");
            }
            return new Participation(mode, parts.length == 1 ? List.of() : List.of(parts[1].split(",", -1)));
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Invalid space participation setting for " + author, invalid);
        }
    }

    static boolean validSelection(Participation next, Participation previous, Set<String> eligible,
                                  Predicate<String> ownedContact) {
        return next.selected().stream().allMatch(id -> eligible.contains(id)
                || previous.selected().contains(id) && ownedContact.test(id));
    }

    static List<String> automaticTargets(Participation participation, List<String> eligible) {
        return switch (participation.mode()) {
            case ALL -> List.copyOf(eligible);
            case SELECTED -> {
                var selected = new HashSet<>(participation.selected());
                yield eligible.stream().filter(selected::contains).toList();
            }
            case SMART, OFF -> List.of();
        };
    }

    static void write(Path world, UUID author, Participation next) throws IOException {
        var settings = load(world);
        String key = author.toString();
        if (next == null) {
            settings.remove(key);
        } else {
            settings.setProperty(key, next.mode().name()
                    + (next.selected().isEmpty() ? "" : ":" + String.join(",", next.selected())));
        }
        save(world, settings);
    }

    private static void save(Path world, Properties settings) throws IOException {
        Path target = file(world);
        Files.createDirectories(target.getParent());
        Path temporary = Files.createTempFile(target.getParent(), "space-participation-", ".tmp");
        try {
            try (var writer = Files.newBufferedWriter(temporary)) {
                settings.store(writer, null);
            }
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
