// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.sluice.github;

import com.botmaker.sluice.Json;
import org.snakeyaml.engine.v2.api.Load;
import org.snakeyaml.engine.v2.api.LoadSettings;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** GitHub over its REST API. */
final class GitHubRest implements GitHub {

    private static final String API = "https://api.github.com";
    private static final Duration TIMEOUT = Duration.ofSeconds(20);

    private final String token;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();

    GitHubRest(String token) {
        this.token = token;
    }

    @Override
    public Optional<List<Run>> runs(Repo repo, String branch) {
        // Pushes only: a pull request from a fork's branch of the same name is not this branch's build.
        return get("/repos/" + repo.owner() + "/" + repo.name() + "/actions/runs?event=push&per_page=100&branch="
                + URLEncoder.encode(branch, StandardCharsets.UTF_8)).map(GitHubRest::runs);
    }

    @Override
    public Optional<String> rerunFailed(Repo repo, Run run) {
        Optional<Long> id = run.id();
        if (id.isEmpty()) {
            return Optional.of("no run id in " + run.url());
        }
        HttpRequest request = request("/repos/" + repo.owner() + "/" + repo.name() + "/actions/runs/" + id.get()
                + "/rerun-failed-jobs").POST(HttpRequest.BodyPublishers.noBody()).build();
        try {
            int status = http.send(request, HttpResponse.BodyHandlers.ofString()).statusCode();
            return status == 201 ? Optional.empty() : Optional.of("GitHub answered " + status);
        } catch (IOException e) {
            return Optional.of("GitHub did not answer (" + e.getMessage() + ")");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.of("interrupted");
        }
    }

    @Override
    public Optional<String> failedLog(Repo repo, Run run) {
        Optional<Long> id = run.id();
        String jobs = "/repos/" + repo.owner() + "/" + repo.name() + "/actions/";
        Optional<List<Long>> failed = id.flatMap(at -> get(jobs + "runs/" + at + "/jobs?filter=latest&per_page=100"))
                .map(GitHubRest::failedJobs);
        if (failed.isEmpty() || failed.get().isEmpty()) {
            return Optional.empty();
        }
        StringBuilder log = new StringBuilder();
        for (long job : failed.get()) {
            Optional<String> one = redirected(jobs + "jobs/" + job + "/logs");
            if (one.isEmpty()) {
                return Optional.empty();
            }
            log.append(one.get()).append('\n');
        }
        return Optional.of(log.toString());
    }

    /** The ids of an answer's jobs that failed; JSON is read as the YAML it also is. */
    static List<Long> failedJobs(String json) {
        List<Long> ids = new ArrayList<>();
        try {
            Object root = new Load(LoadSettings.builder().build()).loadFromString(json);
            if (root instanceof Map<?, ?> map && map.get("jobs") instanceof List<?> list) {
                for (Object item : list) {
                    if (item instanceof Map<?, ?> job && "failure".equals(text(job, "conclusion"))
                            && job.get("id") instanceof Number number) {
                        ids.add(number.longValue());
                    }
                }
            }
        } catch (RuntimeException unreadable) {
            // An answer that is not what GitHub documents holds no job.
        }
        return List.copyOf(ids);
    }

    /**
     * What {@code path} redirects to: GitHub answers a log with a short-lived link to its storage, fetched without
     * the token.
     */
    private Optional<String> redirected(String path) {
        try {
            HttpResponse<Void> answer = http.send(request(path).GET().build(), HttpResponse.BodyHandlers.discarding());
            Optional<String> location = answer.headers().firstValue("Location");
            if (answer.statusCode() != 302 || location.isEmpty()) {
                return Optional.empty();
            }
            HttpResponse<String> log = http.send(HttpRequest.newBuilder(URI.create(location.get())).timeout(TIMEOUT)
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            return log.statusCode() == 200 ? Optional.of(log.body()) : Optional.empty();
        } catch (IOException | IllegalArgumentException e) {
            return Optional.empty();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        }
    }

    @Override
    public Optional<String> release(Repo repo, String tag, String body) {
        String json = "{\"tag_name\": " + Json.quote(tag) + ", \"name\": " + Json.quote(tag) + ", \"body\": "
                + Json.quote(body) + "}";
        HttpRequest request = request("/repos/" + repo.owner() + "/" + repo.name() + "/releases")
                .POST(HttpRequest.BodyPublishers.ofString(json)).build();
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 201) {
                return Optional.empty();
            }
            if (response.statusCode() == 422 && response.body().contains("already_exists")) {
                return notesOnExisting(repo, tag, body);
            }
            return Optional.of("GitHub answered " + response.statusCode());
        } catch (IOException e) {
            return Optional.of("GitHub did not answer (" + e.getMessage() + ")");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.of("interrupted");
        }
    }

    /**
     * The page exists already: a resumed release asked before, or the tag's own CI made it to attach its packages.
     * Notes it lacks are written; notes it has are left as they are.
     */
    private Optional<String> notesOnExisting(Repo repo, String tag, String body)
            throws IOException, InterruptedException {
        String releases = "/repos/" + repo.owner() + "/" + repo.name() + "/releases";
        Optional<Existing> existing = get(releases + "/tags/" + URLEncoder.encode(tag, StandardCharsets.UTF_8))
                .flatMap(GitHubRest::existing);
        if (existing.isEmpty()) {
            return Optional.of("the release page exists, but GitHub did not say what it holds");
        }
        if (body.isBlank() || !existing.get().body().isBlank()) {
            return Optional.empty();
        }
        HttpRequest patch = request(releases + "/" + existing.get().id())
                .method("PATCH", HttpRequest.BodyPublishers.ofString("{\"body\": " + Json.quote(body) + "}"))
                .build();
        int status = http.send(patch, HttpResponse.BodyHandlers.ofString()).statusCode();
        return status == 200 ? Optional.empty()
                : Optional.of("the release page exists, and GitHub answered " + status + " to its notes");
    }

    /** A release page as GitHub describes it. */
    record Existing(long id, String body) {
    }

    /** The id and notes of a release page from GitHub's answer; empty when the answer holds no id. */
    static Optional<Existing> existing(String json) {
        try {
            Object root = new Load(LoadSettings.builder().build()).loadFromString(json);
            if (root instanceof Map<?, ?> map && map.get("id") instanceof Number id) {
                return Optional.of(new Existing(id.longValue(), text(map, "body")));
            }
        } catch (RuntimeException unreadable) {
            // Not what GitHub documents.
        }
        return Optional.empty();
    }

    /** The runs of an answer; JSON is read as the YAML it also is. */
    static List<Run> runs(String json) {
        List<Run> runs = new ArrayList<>();
        try {
            Object root = new Load(LoadSettings.builder().build()).loadFromString(json);
            if (root instanceof Map<?, ?> map && map.get("workflow_runs") instanceof List<?> list) {
                for (Object item : list) {
                    if (item instanceof Map<?, ?> run) {
                        runs.add(new Run(text(run, "name"), text(run, "status"), text(run, "conclusion"),
                                text(run, "html_url"), text(run, "head_sha"), text(run, "path"),
                                text(run, "updated_at")));
                    }
                }
            }
        } catch (RuntimeException unreadable) {
            // An answer that is not what GitHub documents holds no run.
        }
        return List.copyOf(runs);
    }

    private static String text(Map<?, ?> map, String key) {
        Object value = map.get(key);
        return value == null ? "" : value.toString();
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create(API + path)).timeout(TIMEOUT)
                .header("Authorization", "Bearer " + token)
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28");
    }

    private Optional<String> get(String path) {
        HttpRequest request = request(path).GET().build();
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            return response.statusCode() == 200 ? Optional.of(response.body()) : Optional.empty();
        } catch (IOException e) {
            return Optional.empty();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        }
    }
}
