package com.xyz.ui;

import com.xyz.agent.AgentException;
import com.xyz.agent.Session;
import com.xyz.agent.SessionState;
import com.xyz.agent.SessionStore;
import com.xyz.auth.AuthState;
import com.xyz.auth.BrowserLogin;
import com.xyz.auth.Membership;
import com.xyz.auth.SupabaseClient;
import com.xyz.auth.SupabaseConfig;
import com.xyz.collect.CollectorBusyException;
import com.xyz.collect.CollectorEngine;
import com.xyz.collect.Collectors;
import com.xyz.collect.DisplayTarget;
import com.xyz.collect.EvidenceStore;
import com.xyz.collect.RobotScreenshots;
import com.xyz.collect.ScreenshotProvider;
import com.xyz.sync.AppContext;
import com.xyz.sync.Outbox;
import com.xyz.sync.Recovery;
import com.xyz.sync.Uploader;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.stage.Stage;
import javafx.util.Duration;

import java.io.IOException;
import java.time.Instant;
import java.util.List;

/**
 * Minimal Phase 1 employee window. All state changes go through the
 * shared {@link AgentService} (same class the CLI uses); this class
 * keeps no authoritative session copy and only re-renders snapshots.
 */
public final class MainApp extends Application {
    private AppContext ctx;
    private Session last = Session.idle();
    private CollectorEngine engine; // null when another collector owns the lock

    private Label identityLabel;
    private Label membershipLabel;
    private TextField workspaceField;
    private Label stateLabel;
    private Label elapsedLabel;
    private TextField breakField;
    private Button clockInBtn;
    private Button clockOutBtn;
    private Button breakBtn;
    private Button resumeBtn;
    private Button signInBtn;
    private Button uploadBtn;
    private Label warnLabel;
    private Button recoverBtn;
    private TextField displayField;
    private Button displayApplyBtn;
    private Label collectionLabel;
    private Label screenshotLabel;
    private Label connectionLabel;
    private Label pendingLabel;
    private Label lastUploadLabel;
    private Label errorLabel;

    @Override
    public void start(Stage stage) throws Exception {
        ctx = AppContext.open();
        last = ctx.agent().status();

        identityLabel = new Label();
        identityLabel.setWrapText(true);
        membershipLabel = new Label();
        membershipLabel.setWrapText(true);
        workspaceField = new TextField("TEST-WS");
        stateLabel = new Label();
        elapsedLabel = new Label();
        breakField = new TextField();
        breakField.setPromptText("Break reason, e.g. Lunch");
        clockInBtn = new Button("Clock in");
        clockOutBtn = new Button("Clock out");
        breakBtn = new Button("Start break");
        resumeBtn = new Button("Resume");
        signInBtn = new Button("Sign in with browser");
        uploadBtn = new Button("Upload pending");
        collectionLabel = new Label();
        collectionLabel.setWrapText(true);
        screenshotLabel = new Label();
        screenshotLabel.setWrapText(true);
        connectionLabel = new Label();
        connectionLabel.setWrapText(true);
        pendingLabel = new Label();
        lastUploadLabel = new Label();
        errorLabel = new Label();
        errorLabel.setWrapText(true);

        clockInBtn.setOnAction(e -> doAction(() -> {
            String ws = workspaceField.getText();
            last = ctx.agent().clockIn(ws, ctx.employeeFor(ws == null ? "" : ws.trim()));
        }));
        clockOutBtn.setOnAction(e -> doAction(() -> {
            last = ctx.agent().clockOut();
        }));
        breakBtn.setOnAction(e -> doAction(() -> {
            last = ctx.agent().startBreak(breakField.getText());
        }));
        resumeBtn.setOnAction(e -> doAction(() -> {
            last = ctx.agent().resume();
        }));
        signInBtn.setOnAction(e -> runLogin());
        uploadBtn.setOnAction(e -> runUpload());
        warnLabel = new Label();
        warnLabel.setWrapText(true);
        warnLabel.setStyle("-fx-text-fill: #8a1f1f;");
        recoverBtn = new Button("Acknowledge & resume collection");
        recoverBtn.setOnAction(e -> {
            Recovery.Notice notice = Recovery.pending(ctx.store().dir());
            if (notice == null || "?".equals(notice.sessionId())) {
                errorLabel.setText("Nothing to recover.");
            } else if (Recovery.acknowledge(ctx.store().dir())) {
                errorLabel.setText(Recovery.summarize(notice, ctx.evidence())
                        + " Acknowledged: collection may resume.");
            } else {
                errorLabel.setText("Already acknowledged: waiting for the collector to resume.");
            }
            refresh();
        });
        displayField = new TextField("0");
        displayField.setPrefColumnCount(4);
        try {
            displayField.setText(String.valueOf(Collectors.displayTarget(ctx).get()));
        } catch (IOException ignored) {
            // Default stands.
        }
        displayApplyBtn = new Button("Apply");
        displayApplyBtn.setOnAction(e -> {
            try {
                int idx = Integer.parseInt(displayField.getText().trim());
                Collectors.displayTarget(ctx).set(idx);
                errorLabel.setText("Display target: display-" + idx + " (used from the next capture).");
            } catch (NumberFormatException ex) {
                errorLabel.setText("Display must be a number.");
            } catch (IOException ex) {
                errorLabel.setText("Cannot save display: " + ex.getMessage());
            }
            refresh();
        });

        GridPane grid = new GridPane();
        ColumnConstraints c0 = new ColumnConstraints();
        c0.setMinWidth(110);
        ColumnConstraints c1 = new ColumnConstraints();
        c1.setHgrow(javafx.scene.layout.Priority.ALWAYS);
        c1.setMaxWidth(340);
        grid.getColumnConstraints().addAll(c0, c1);
        stateLabel.setWrapText(true);
        grid.setPadding(new Insets(16));
        grid.setHgap(8);
        grid.setVgap(8);
        int r = 0;
        grid.add(identityLabel, 0, r++, 2, 1);
        grid.add(signInBtn, 0, r++, 2, 1);
        grid.add(membershipLabel, 0, r++, 2, 1);
        grid.add(uploadBtn, 0, r++, 2, 1);
        grid.add(warnLabel, 0, r++, 2, 1);
        grid.add(recoverBtn, 0, r++, 2, 1);
        grid.add(new Label("Workspace:"), 0, r);
        grid.add(workspaceField, 1, r++);
        grid.add(clockInBtn, 0, r);
        grid.add(clockOutBtn, 1, r++);
        grid.add(new Label("State:"), 0, r);
        grid.add(stateLabel, 1, r++);
        grid.add(new Label("Elapsed:"), 0, r);
        grid.add(elapsedLabel, 1, r++);
        grid.add(new Label("Break reason:"), 0, r);
        grid.add(breakField, 1, r++);
        grid.add(breakBtn, 0, r);
        grid.add(resumeBtn, 1, r++);
        grid.add(new Label("CPU/RAM:"), 0, r);
        grid.add(collectionLabel, 1, r++);
        grid.add(new Label("Display:"), 0, r);
        javafx.scene.layout.HBox displayBox = new javafx.scene.layout.HBox(8, displayField,
                displayApplyBtn);
        grid.add(displayBox, 1, r++);
        grid.add(screenshotLabel, 0, r++, 2, 1);
        grid.add(connectionLabel, 0, r++, 2, 1);
        grid.add(pendingLabel, 0, r++, 2, 1);
        grid.add(lastUploadLabel, 0, r++, 2, 1);
        grid.add(errorLabel, 0, r++, 2, 1);

        refresh();
        Timeline ticker = new Timeline(new KeyFrame(Duration.seconds(1), e -> refresh()));
        ticker.setCycleCount(Timeline.INDEFINITE);
        ticker.play();

        try {
            engine = Collectors.engine(ctx, null, null, null);
            engine.startScheduler();
        } catch (CollectorBusyException e) {
            engine = null; // observer mode: another collector owns the lock
        } catch (IOException | IllegalArgumentException e) {
            engine = null;
            errorLabel.setText("Collector could not start: " + e.getMessage());
        }

        stage.setTitle("xyz — employee (Phase 1)");
        stage.setScene(new Scene(grid, 480, 660));
        stage.setOnCloseRequest(e -> {
            boolean ownCollecting = engine != null;
            Long separatePid = null;
            if (!ownCollecting) {
                var hb = CollectorEngine.readHeartbeat(ctx.store().dir());
                if (hb.isPresent() && hb.get().active()) {
                    separatePid = hb.get().pid();
                }
            }
            if (ownCollecting) {
                engine.stop();
                engine = null;
            }
            try {
                Session s = ctx.agent().status();
                String msg = CloseMessages.message(s.isActive(),
                        s.sessionId() + ", " + s.state(), ownCollecting, separatePid);
                if (msg != null) {
                    Alert alert = new Alert(Alert.AlertType.INFORMATION, msg,
                            ButtonType.OK, ButtonType.CANCEL);
                    alert.setHeaderText("Closing with an open session");
                    var choice = alert.showAndWait();
                    if (choice.isEmpty() || choice.get() == ButtonType.CANCEL) {
                        e.consume(); // stay open; nothing was clocked out
                        if (ownCollecting) {
                            try {
                                engine = Collectors.engine(ctx, null, null, null);
                                engine.startScheduler();
                            } catch (Exception restartEx) {
                                engine = null; // observer mode; refresh() will say so
                            }
                        }
                        return;
                    }
                }
            } catch (IOException ex) {
                // Closing anyway; state already persisted.
            }
            Platform.exit();
        });
        stage.show();
    }

    @Override
    public void stop() {
        if (engine != null) {
            engine.stop();
        }
    }

    private void doAction(IoAction action) {
        errorLabel.setText("");
        try {
            action.run();
            last = ctx.agent().status();
        } catch (AgentException | IOException ex) {
            errorLabel.setText("Error: " + ex.getMessage());
            try {
                last = ctx.agent().status();
            } catch (IOException ignored) {
                // keep last snapshot
            }
        }
        refresh();
    }

    private void runLogin() {
        SupabaseConfig config = ctx.config();
        if (config == null) {
            errorLabel.setText("No xyz.properties. Copy config/xyz.sample.properties to "
                    + new SessionStore().dir().resolve("xyz.properties") + " first.");
            return;
        }
        signInBtn.setDisable(true);
        errorLabel.setText("Browser sign-in running (" + config.provider() + ") ...");
        Task<String> task = new Task<>() {
            @Override
            protected String call() throws Exception {
                AuthState state = BrowserLogin.login(config, new SupabaseClient(config),
                        BrowserLogin.desktopOpener(), java.time.Duration.ofMinutes(2));
                ctx.auth().save(state);
                List<Membership> memberships =
                        ctx.refreshMemberships(new SupabaseClient(config), state);
                String who = state.email() == null ? state.userId()
                        : state.email() + " (" + state.userId() + ")";
                return memberships.isEmpty() ? who + " — no workspace memberships"
                        : who + " — " + memberships.size() + " workspace(s)";
            }
        };
        task.setOnSucceeded(e -> {
            signInBtn.setDisable(false);
            errorLabel.setText("Signed in: " + task.getValue()
                    + (ctx.auth().isPersisting() ? " (token persisted, dev-only mode)"
                    : " (memory-only sign-in)"));
            refresh();
        });
        task.setOnFailed(e -> {
            signInBtn.setDisable(false);
            Throwable t = task.getException();
            errorLabel.setText("Sign-in failed: "
                    + (t == null ? "unknown error" : t.getMessage()));
            refresh();
        });
        new Thread(task, "xyz-login").start();
    }

    private void runUpload() {
        uploadBtn.setDisable(true);
        errorLabel.setText("Uploading ...");
        Task<String> task = new Task<>() {
            @Override
            protected String call() throws Exception {
                List<Uploader.Result> results = ctx.uploader().upload(null);
                if (results.isEmpty()) {
                    return "Nothing pending for upload.";
                }
                StringBuilder sb = new StringBuilder();
                for (Uploader.Result r : results) {
                    sb.append(r.uploaded() ? "ok: " : r.skipped() ? "skip: " : "fail: ")
                            .append(r.message()).append(' ');
                }
                return sb.toString().trim();
            }
        };
        task.setOnSucceeded(e -> {
            uploadBtn.setDisable(false);
            errorLabel.setText(task.getValue());
            refresh();
        });
        task.setOnFailed(e -> {
            uploadBtn.setDisable(false);
            Throwable t = task.getException();
            String msg = t == null ? "unknown error" : t.getMessage();
            ctx.outbox().recordFailure(null, msg);
            errorLabel.setText("Upload error: " + msg
                    + " (pending kept for retry). Next: " + Outbox.suggestAction(msg));
            refresh();
        });
        new Thread(task, "xyz-upload").start();
    }

    private void refresh() {
        try {
            last = ctx.agent().status();
        } catch (IOException e) {
            errorLabel.setText("Storage error: " + e.getMessage());
            return;
        }
        AuthState login = ctx.auth().current();
        identityLabel.setText(login == null ? "Not signed in (local-only sessions)"
                : "Signed in: " + (login.email() == null ? login.userId()
                : login.email() + " (" + login.userId() + ")"));
        if (login != null) {
            List<Membership> cached = ctx.memberships().load(login.userId());
            membershipLabel.setText(cached.isEmpty() ? "Workspaces: none cached"
                    : "Workspaces: " + String.join(", ",
                    cached.stream().map(Membership::workspaceCode).toList()));
        } else {
            membershipLabel.setText("Workspaces: sign in to verify membership");
        }
        SupabaseConfig config = ctx.config();
        connectionLabel.setText(config == null ? "Connection: no Supabase config (local mode)"
                : "Connection: " + config.url().replaceFirst("^https://", ""));
        stateLabel.setText(last.state().name()
                + (last.isActive() ? " (open)" : "")
                + ("none".equals(last.sessionId()) ? "" : " · " + shortId(last.sessionId())));
        if (last.clockInTime() != null && !"none".equals(last.sessionId())) {
            Instant end = last.clockOutEpochMilli() == null
                    ? Instant.now() : Instant.ofEpochMilli(last.clockOutEpochMilli());
            long s = end.getEpochSecond() - last.clockInTime().getEpochSecond();
            elapsedLabel.setText(String.format("%d:%02d:%02d%s", s / 3600, (s % 3600) / 60, s % 60,
                    last.clockOutEpochMilli() == null ? " (ongoing)" : " (final)"));
        } else {
            elapsedLabel.setText("—");
        }
        java.util.Optional<CollectorEngine.Heartbeat> hb =
                CollectorEngine.readHeartbeat(ctx.store().dir());
        boolean collecting = hb.isPresent() && hb.get().active();
        String collectorNote = collecting ? "collector running (pid " + hb.get().pid() + ")"
                : engine != null ? "collector: this window"
                : "collector: not running (xyz collect)";
        if (hb.isPresent() && hb.get().lastError() != null) {
            collectorNote += " [! " + hb.get().lastError() + "]";
        }
        try {
            EvidenceStore evidence = ctx.evidence();
            String lastSample = "none yet";
            String lastCapture = "none yet";
            int samples = 0;
            int pendingShots = 0;
            int totalShots = 0;
            for (String sid : evidence.sessionsWithEvidence()) {
                var list = evidence.pendingSamples(sid);
                samples += list.size();
                if (sid.equals(last.sessionId()) && !list.isEmpty()) {
                    var latest = list.get(list.size() - 1);
                    lastSample = (latest.cpuPct() == null ? "cpu n/a"
                            : String.format("cpu %.0f%%", latest.cpuPct()))
                            + (latest.memUsedBytes() == null || latest.memTotalBytes() == null
                            ? ", mem n/a" : ", mem " + latest.memUsedBytes() / 1048576
                            + "/" + latest.memTotalBytes() / 1048576 + "MB")
                            + (latest.error() == null ? "" : " (" + latest.error() + ")");
                }
                var all = evidence.allShots(sid);
                totalShots += all.size();
                for (var shot : all) {
                    if (!"done".equals(shot.uploadState())) {
                        pendingShots++;
                    }
                }
                if (sid.equals(last.sessionId()) && !all.isEmpty()) {
                    var latest = all.get(all.size() - 1);
                    lastCapture = latest.displayId() + " " + latest.widthPx() + "x"
                            + latest.heightPx() + " " + latest.uploadState();
                }
            }
            collectionLabel.setText(last.isCollectionPaused()
                    ? "paused (" + last.state().name().toLowerCase() + ") · " + collectorNote
                    : "sampling · last " + lastSample + " · " + collectorNote);
            float quality = ctx.config() == null ? 0.7f : ctx.config().shotQuality();
            ScreenshotProvider.Probe probe = new RobotScreenshots(quality).probe();
            screenshotLabel.setText("Screenshots: " + probe.status().name().toLowerCase()
                    + (probe.error() == null ? "" : " (" + probe.error() + ")")
                    + " · last " + lastCapture);
            long maxBytes = ctx.config() == null ? 256L * 1024L * 1024L
                    : ctx.config().maxStoreBytes();
            pendingLabel.setText("Pending uploads: " + ctx.outbox().pendingCount()
                    + " sessions · " + samples + " samples · " + pendingShots + "/" + totalShots
                    + " shots · " + evidence.storageBytes() + "/" + maxBytes + " bytes");
        } catch (IOException e) {
            collectionLabel.setText("collector: ? (" + e.getMessage() + ")");
            pendingLabel.setText("Pending uploads: ?");
        }
        try {
            Outbox outbox = ctx.outbox();
            String uploadState = "local only";
            if (!"none".equals(last.sessionId()) && last.clockOutEpochMilli() != null) {
                if (outbox.isUploaded(last.sessionId())) {
                    uploadState = "confirmed by server";
                } else if (outbox.pending().stream().anyMatch(
                        p -> p.session().sessionId().equals(last.sessionId()))) {
                    uploadState = "pending (use Upload)";
                }
            }
            pendingLabel.setText(pendingLabel.getText()
                    + " · session: " + uploadState);
            Outbox.LastUpload lu = outbox.lastUpload();
            Outbox.Failure failure = outbox.lastFailure();
            boolean failedNow = failure != null
                    && (lu == null || failure.atEpochMilli() >= lu.atEpochMilli());
            lastUploadLabel.setText("Last upload: " + (lu == null ? "n/a"
                    : shortId(lu.sessionId()) + " at "
                    + Instant.ofEpochMilli(lu.atEpochMilli())) + " · session: " + uploadState
                    + (failedNow ? " · FAILED: " + failure.message()
                    + " Next: " + Outbox.suggestAction(failure.message()) : ""));
        } catch (IOException e) {
            pendingLabel.setText("Pending uploads: ?");
        }

        boolean active = last.isActive();
        boolean running = last.state() == SessionState.RUNNING;
        boolean onBreak = last.state() == SessionState.ON_BREAK;
        clockInBtn.setDisable(active);
        clockOutBtn.setDisable(!active);
        breakBtn.setDisable(!running);
        resumeBtn.setDisable(!onBreak);
        workspaceField.setDisable(active);

        if (active && !collecting) {
            Recovery.noteIfAbsent(ctx.store().dir(), last);
        }
        Recovery.Notice notice = Recovery.pending(ctx.store().dir());
        boolean needsAck = notice != null && notice.sessionId().equals(last.sessionId());
        recoverBtn.setVisible(needsAck);
        recoverBtn.setManaged(needsAck);
        StringBuilder warn = new StringBuilder();
        if (needsAck) {
            warn.append("Session interrupted by restart: collection PAUSED. ")
                    .append("Acknowledge to resume, or clock out. ");
        }
        if (running && !collecting && !needsAck) {
            warn.append("WARNING: session is RUNNING but no collector is operating; "
                    + "this interval is not recorded coverage. "
                    + "Run xyz collect (or keep this window open) to resume recording. ");
        }
        warnLabel.setText(warn.toString());
        warnLabel.setVisible(warn.length() > 0);
        warnLabel.setManaged(warn.length() > 0);
    }

    private static String shortId(String id) {
        return id.length() > 13 ? id.substring(0, 13) + "…" : id;
    }

    private interface IoAction {
        void run() throws AgentException, IOException;
    }

    public static void main(String[] args) {
        launch(args);
    }
}
