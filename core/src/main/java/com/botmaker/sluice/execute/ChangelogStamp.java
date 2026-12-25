// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.sluice.execute;

import com.botmaker.sluice.Changelog;
import com.botmaker.sluice.Refusal;
import com.botmaker.sluice.Runner;
import com.botmaker.sluice.Version;
import com.botmaker.sluice.model.Module;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The release commit stamps {@code ## [Unreleased]} of a module's {@code CHANGELOG.md} as {@code ## [x.y.z] —
 * date}: that heading's line and nothing else, so the commit carries no reformatting of a file somebody edits all
 * week. The first {@code [Unreleased]} only: a changelog holding a stamped section and a fresh one is the usual
 * state, and the fresh one is the release being cut.
 *
 * <p>Idempotent: a file that already has the version's heading is a resumed release's, and is left alone.
 */
final class ChangelogStamp {

    private static final Pattern UNRELEASED = Pattern.compile("(?m)^## \\[" + Changelog.UNRELEASED + "]");
    /** {@code [Unreleased]}'s section up to the next one, for one found to say nothing. */
    private static final Pattern EMPTY_UNRELEASED = Pattern.compile("(?ms)^## \\[" + Changelog.UNRELEASED
            + "].*?(?=^## |\\z)");

    private ChangelogStamp() {
    }

    /**
     * Gives {@code version} the notes of {@code failed}, the version it replaces, whose tag nothing serves: that
     * section's heading becomes {@code [Unreleased]}'s, which {@link #stamp} then stamps, in place of one that says
     * nothing. Notes a person wrote under {@code [Unreleased]} since are the new version's, and {@code failed}
     * keeps its own. Idempotent, as {@link #stamp} is.
     */
    static void reopen(Runner runner, Module module, Version failed, Version version) {
        Path file = module.dir().dir().resolve(Changelog.FILE);
        if (!Files.isRegularFile(file)) {
            return;
        }
        String text = read(file);
        if (Changelog.section(text, version.toString()).isPresent()
                || Changelog.section(text, failed.toString()).isEmpty()
                || Changelog.section(text, Changelog.UNRELEASED).filter(Changelog::hasNotes).isPresent()) {
            return;
        }
        runner.say("    " + module + " " + Changelog.FILE + ": the notes of " + failed + ", which failed, are "
                + version + "'s");
        String without = EMPTY_UNRELEASED.matcher(text).replaceFirst("");
        runner.write(file, heading(failed).matcher(without)
                .replaceFirst(Matcher.quoteReplacement("## [" + Changelog.UNRELEASED + "]")));
    }

    static void stamp(Runner runner, Module module, Version version, LocalDate date) {
        Path file = module.dir().dir().resolve(Changelog.FILE);
        if (!Files.isRegularFile(file)) {
            return;
        }
        String text = read(file);
        if (heading(version).matcher(text).find() || !UNRELEASED.matcher(text).find()) {
            return;
        }
        runner.say("    stamping " + module + " " + Changelog.FILE + ": [" + Changelog.UNRELEASED + "] -> ["
                + version + "]");
        runner.replace(file, UNRELEASED, Matcher.quoteReplacement("## [" + version + "] — " + date));
    }

    /** The whole line that heads {@code version}'s section. */
    private static Pattern heading(Version version) {
        return Pattern.compile("(?m)^## \\[" + Pattern.quote(version.toString()) + "].*$");
    }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new Refusal(file + ": could not be read (" + e.getMessage() + ")");
        }
    }
}
