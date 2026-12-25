// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.sluice.execute;

import com.botmaker.sluice.Git;
import com.botmaker.sluice.Refusal;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * One release at a time per umbrella: a file under the umbrella's git directory naming the run holding it, its
 * pid and host. A lock whose pid no longer runs on this host was left by a killed run (Ctrl-C, a crash) and is
 * taken over, said; a lock held on another host is refused, since nothing here can tell whether it still runs.
 */
final class Lock implements AutoCloseable {

    static final String FILE = "sluice.lock";

    private final Path file;
    private final String mine;

    private Lock(Path file, String mine) {
        this.file = file;
        this.mine = mine;
    }

    /**
     * Whether a release holds {@code umbrella}'s lock now: its file is there and its holder still runs, or runs on
     * another host, where nothing here can tell. False for a folder that is no git repository.
     */
    static boolean held(Path umbrella) {
        return file(umbrella).filter(Files::isRegularFile).map(file -> !dead(holder(file))).orElse(false);
    }

    /** Takes the umbrella's lock, or refuses naming who holds it. */
    static Lock take(Path umbrella, Consumer<String> say) {
        Path file = file(umbrella)
                .orElseThrow(() -> new Refusal(umbrella + " is not a git repository, so it holds no lock"));
        String mine = "pid=" + ProcessHandle.current().pid() + "\nhost=" + host() + "\nsince=" + Instant.now()
                + "\n";
        try {
            if (created(file, mine)) {
                return new Lock(file, mine);
            }
            refuseLive(file, holder(file));
            return takeOver(file, mine, say);
        } catch (IOException e) {
            throw new Refusal(file + ": the lock could not be taken (" + e.getMessage() + ")");
        }
    }

    /**
     * Replaces a dead run's lock, one run at a time: whoever waited here reads the holder again, which is then the
     * run that went first. The operating system lets the guard go when a run is killed, so its file stays.
     */
    private static synchronized Lock takeOver(Path file, String mine, Consumer<String> say) throws IOException {
        try (FileChannel guard = FileChannel.open(file.resolveSibling(FILE + ".guard"), StandardOpenOption.CREATE,
                StandardOpenOption.WRITE); FileLock ignored = guard.lock()) {
            if (Files.exists(file)) {
                Map<String, String> holder = holder(file);
                refuseLive(file, holder);
                say.accept("taking over the lock of " + who(holder) + ", which no longer runs");
                Files.deleteIfExists(file);
            }
            if (!created(file, mine)) {
                throw new Refusal(file + ": the lock was taken by another run while this one took it over");
            }
            return new Lock(file, mine);
        }
    }

    /** Writes the lock file, or says it is there already. */
    private static boolean created(Path file, String mine) throws IOException {
        try {
            Files.writeString(file, mine, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            return true;
        } catch (FileAlreadyExistsException held) {
            return false;
        }
    }

    private static void refuseLive(Path file, Map<String, String> holder) {
        if (!dead(holder)) {
            throw new Refusal("another release holds the lock: " + who(holder)
                    + "\n     When no release runs there any more, delete " + file);
        }
    }

    private static String who(Map<String, String> holder) {
        return "pid " + holder.getOrDefault("pid", "?") + " on " + holder.getOrDefault("host", "?")
                + " since " + holder.getOrDefault("since", "?");
    }

    private static Optional<Path> file(Path umbrella) {
        return Git.line(umbrella, "rev-parse", "--absolute-git-dir").map(Path::of).map(dir -> dir.resolve(FILE));
    }

    /** Whether the holder is a run of this host that no longer runs. */
    private static boolean dead(Map<String, String> holder) {
        if (!host().equals(holder.get("host"))) {
            return false;
        }
        try {
            long pid = Long.parseLong(holder.getOrDefault("pid", ""));
            return ProcessHandle.of(pid).map(handle -> !handle.isAlive()).orElse(true);
        } catch (NumberFormatException unreadable) {
            return false;
        }
    }

    private static Map<String, String> holder(Path file) {
        Map<String, String> holder = new LinkedHashMap<>();
        try {
            Files.readAllLines(file).forEach(line -> {
                int at = line.indexOf('=');
                if (at > 0) {
                    holder.put(line.substring(0, at), line.substring(at + 1));
                }
            });
        } catch (IOException unreadable) {
            // A lock that cannot be read is held by nobody known: refused, never taken over.
        }
        return holder;
    }

    static String host() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (IOException e) {
            return Optional.ofNullable(System.getenv("COMPUTERNAME")).or(() -> Optional.ofNullable(
                    System.getenv("HOSTNAME"))).orElse("unknown");
        }
    }

    /** Lets the lock go, unless another run has taken it over meanwhile. */
    @Override
    public void close() {
        try {
            if (Files.isRegularFile(file) && Files.readString(file).equals(mine)) {
                Files.delete(file);
            }
        } catch (IOException ignored) {
            // A lock that will not go is reported by the next run, with the file to delete.
        }
    }
}
