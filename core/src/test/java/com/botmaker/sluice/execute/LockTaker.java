// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.sluice.execute;

import com.botmaker.sluice.Refusal;

import java.io.IOException;
import java.nio.file.Path;

/** Another process that takes an umbrella's lock: prints {@code asking}, then its answer, and holds until told. */
final class LockTaker {

    static final String ASKING = "asking";
    static final String TAKEN = "taken";
    static final String REFUSED = "refused";

    private LockTaker() {
    }

    public static void main(String[] args) throws IOException {
        System.out.println(ASKING);
        try (Lock ignored = Lock.take(Path.of(args[0]), line -> { })) {
            System.out.println(TAKEN);
            System.in.read();
        } catch (Refusal refusal) {
            System.out.println(REFUSED);
        }
    }

    static Process start(Path umbrella) throws IOException {
        return new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"), LockTaker.class.getName(), umbrella.toString())
                .redirectError(ProcessBuilder.Redirect.INHERIT).start();
    }
}
