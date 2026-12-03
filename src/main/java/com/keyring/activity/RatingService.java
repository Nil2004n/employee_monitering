package com.keyring.activity;

import com.keyring.agent.Session;
import com.keyring.collect.EvidenceStore;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Computes the activity-based rating when a session closes, from the stored activity windows and a local policy
 * file, and stores the derived record (encrypted) for upload. Best effort: a failure never reaches clock-out.
 *
 * <p>With no applicable policy no rating is generated and everything stays uncategorized. The policy file
 * ({@code policy.json}) is a SYNTHETIC local fixture in Phase 2B; it is never uploaded and cannot publish rules to
 * a workspace.
 */
public final class RatingService {
    private final Path profile;
    private final EvidenceStore evidence;
    private final String role;

    public RatingService(Path profile, EvidenceStore evidence, String role) {
        this.profile = profile;
        this.evidence = evidence;
        this.role = role == null ? "employee" : role;
    }

    public static Path policyFile(Path profile) {
        return profile.resolve("policy.json");
    }

    /** The policy for this workspace, or null (none present, invalid, or meant for another workspace). */
    RatingPolicy policyFor(String workspaceCode) {
        try {
            Path f = policyFile(profile);
            if (!Files.isRegularFile(f)) {
                return null;
            }
            RatingPolicy p = RatingPolicy.parse(Files.readString(f, StandardCharsets.UTF_8));
            return p.appliesTo(workspaceCode) ? p : null;
        } catch (IOException e) {
            return null;
        }
    }

    /** Returns the stored rating, or null when none was generated. */
    public RatingEngine.Rating finalizeSession(Session done) {
        try {
            RatingPolicy policy = policyFor(done.workspaceCode());
            if (policy == null || done.clockOutEpochMilli() == null) {
                return null;
            }
            List<ActivityWindow> windows = new ArrayList<>();
            for (String j : evidence.activityWindows(done.sessionId())) {
                try {
                    windows.add(ActivityWindow.fromJson(j));
                } catch (IOException damaged) {
                    // a damaged window is simply not observed
                }
            }
            if (windows.isEmpty()) {
                return null; // nothing was measured: no rating and no pretence
            }
            RatingEngine.Rating r = RatingEngine.compute(done.sessionId(), windows, RatingEngine.runningMs(done),
                    policy, role, System.currentTimeMillis());
            evidence.writeRating(done.sessionId(), r.toJson());
            evidence.writeLastRating(r.toJson());
            return r;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }
}
