package com.keyring.ui;

import com.keyring.agent.SessionStore;
import com.keyring.auth.AuthState;
import com.keyring.auth.SupabaseClient;
import com.keyring.auth.SupabaseConfig;
import com.keyring.daemon.AgentClient;
import com.keyring.daemon.AgentLauncher;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.TextArea;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextField;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.util.Duration;

import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Employee window: a client of the background agent. It holds no session or
 * collector state of its own, so opening and closing it changes nothing.
 * All agent calls run off the JavaFX thread.
 */
public final class MainApp extends Application {
    private Path home;
    private AgentClient agent;
    private final ExecutorService polls = daemonPool("keyring-ui-poll");
    private final ExecutorService actions = daemonPool("keyring-ui-action");
    private final AtomicBoolean polling = new AtomicBoolean();
    private volatile Map<String, Object> snapshot = Map.of();
    private volatile boolean agentUp;

    private Label identityLabel;
    private Label membershipLabel;
    private TextField workspaceField;
    private Label stateLabel;
    private Label elapsedLabel;
    private TextField breakField;
    private AgentLifecycle lifecycle;
    private boolean busy;   // a clock-in or clock-out is in progress (FX thread only)
    private Button clockInBtn;
    private Button clockOutBtn;
    private Button breakBtn;
    private Button resumeBtn;
    private Button emailBtn;
    private VBox signInForm;
    private Button uploadBtn;
    private Button startAgentBtn;
    private Label agentLabel;
    private Label warnLabel;
    private Button recoverBtn;
    private TextField displayField;
    private boolean displayLoaded;
    private Label collectionLabel;
    private Label screenshotLabel;
    private Label monitorLabel;
    private Button monitorBtn;
    private Label activityLabel;
    private Button activityBtn;
    private Button appsBtn;
    private Button domainsBtn;
    private Button shotsBtn;
    private Button liveBtn;
    private Label connectionLabel;
    private Label pendingLabel;
    private Label lastUploadLabel;
    private Label errorLabel;

    // ---- assigned tasks ----
    private final javafx.collections.ObservableList<Map<String, Object>> taskRows = javafx.collections.FXCollections.observableArrayList();
    private ListView<Map<String, Object>> taskList;
    private Label tasksNote;
    private Button tasksRefreshBtn;
    private Label activeTaskLabel;
    private Label trackedLabel;
    private Button activeTaskStopBtn;
    private HBox activeTaskBox;
    private volatile boolean tasksLoading;
    private long lastTasksRefresh;
    private boolean taskBusy;
    private Stage taskStage;
    private String activeTaskShown = "";

    @Override
    public void start(Stage stage) {
        home = SessionStore.resolveHome();
        agent = new AgentClient(home);

        identityLabel = wrapped();
        membershipLabel = wrapped();
        agentLabel = wrapped();
        workspaceField = new TextField("TEST-WS");
        stateLabel = wrapped();
        elapsedLabel = new Label();
        breakField = new TextField();
        breakField.setPromptText("Break reason, e.g. Lunch");
        clockInBtn = new Button("Clock in");
        clockOutBtn = new Button("Clock out");
        breakBtn = new Button("Start break");
        resumeBtn = new Button("Resume");
        uploadBtn = new Button("Upload now");
        startAgentBtn = new Button("Start agent");
        collectionLabel = wrapped();
        screenshotLabel = wrapped();
        monitorLabel = wrapped();
        monitorBtn = new Button("Log monitoring…");
        monitorBtn.setOnAction(e -> toggleMonitoring());
        activityLabel = wrapped();
        activityBtn = new Button("Activity monitoring…");
        activityBtn.setOnAction(e -> toggleConsent("enabled", "activity-disclosure", "activity-set",
                "Turn on activity monitoring?"));
        appsBtn = new Button("Application monitoring…");
        appsBtn.setOnAction(e -> toggleConsent("appsEnabled", "apps-disclosure", "apps-set",
                "Turn on application monitoring?"));
        shotsBtn = new Button("Screenshots…");
        shotsBtn.setOnAction(e -> toggleConsent("screenshotsEnabled", "screenshots-disclosure", "screenshots-set",
                "Turn on screenshots?"));
        liveBtn = new Button("Live updates…");
        liveBtn.setOnAction(e -> toggleConsent("liveEnabled", "live-disclosure", "live-set", "Turn on live updates?"));
        domainsBtn = new Button("Browser domain monitoring…");
        domainsBtn.setOnAction(e -> toggleConsent("domainsEnabled", "domains-disclosure", "domains-set",
                "Turn on browser domain monitoring?"));
        connectionLabel = wrapped();
        pendingLabel = wrapped();
        lastUploadLabel = wrapped();
        errorLabel = wrapped();
        tasksNote = wrapped();
        trackedLabel = wrapped();
        tasksRefreshBtn = new Button("Refresh");
        tasksRefreshBtn.setOnAction(e -> refreshTasks());
        taskList = new ListView<>(taskRows);
        taskList.setPrefHeight(170);
        taskList.setPlaceholder(new Label("No tasks assigned to you."));
        taskList.setCellFactory(lv -> new ListCell<>() {
            @Override
            protected void updateItem(Map<String, Object> t, boolean empty) {
                super.updateItem(t, empty);
                setText(empty || t == null ? null : TaskView.rowText(t, ZoneId.systemDefault(), Instant.now(), isOn(t)));
            }
        });
        taskList.setOnMouseClicked(ev -> {
            Map<String, Object> picked = taskList.getSelectionModel().getSelectedItem();
            if (picked != null) {
                openTask(picked);
            }
        });
        activeTaskLabel = wrapped();
        activeTaskStopBtn = new Button("Stop task");
        activeTaskStopBtn.setOnAction(e -> taskAction(null, true, null, null));
        activeTaskBox = new HBox(8, activeTaskLabel, activeTaskStopBtn);
        activeTaskBox.setStyle("-fx-background-color: #e8f3e8; -fx-padding: 6;");
        HBox.setHgrow(activeTaskLabel, Priority.ALWAYS);
        show(activeTaskBox, false);

        lifecycle = new AgentLifecycle(new AgentLifecycle.Control() {
            @Override public boolean isRunning() { return agent.isRunning(); }
            @Override public void start() throws java.io.IOException { AgentLauncher.startDetached(home); }
            @Override public AgentClient.Reply call(String command, Map<String, ?> args, java.time.Duration timeout) throws java.io.IOException {
                return agent.call(command, args, timeout);
            }
        });
        clockInBtn.setOnAction(e -> clockIn());
        clockOutBtn.setOnAction(e -> clockOut());
        breakBtn.setOnAction(e -> send("break",
                Collections.singletonMap("reason", breakField.getText())));
        resumeBtn.setOnAction(e -> send("resume", Map.of()));
        uploadBtn.setOnAction(e -> send("upload", Map.of()));
        TextField emailField = new TextField();
        emailField.setPromptText("Email");
        PasswordField passwordField = new PasswordField();
        passwordField.setPromptText("Password");
        emailBtn = new Button("Sign in");
        emailBtn.setOnAction(e -> {
            String email = emailField.getText().trim();
            char[] password = passwordField.getText().toCharArray();
            passwordField.clear(); // never left on screen or in the control
            if (email.isEmpty() || password.length == 0) {
                errorLabel.setText("Enter an email and a password.");
                return;
            }
            runLogin(config -> new SupabaseClient(config).signInWithPassword(email, password));
        });
        passwordField.setOnAction(e -> emailBtn.fire());
        signInForm = new VBox(6, emailField, passwordField, emailBtn);
        startAgentBtn.setOnAction(e -> startAgent());
        warnLabel = wrapped();
        warnLabel.setStyle("-fx-text-fill: #8a1f1f;");
        recoverBtn = new Button("Acknowledge & resume collection");
        recoverBtn.setOnAction(e -> send("recover", Map.of()));
        displayField = new TextField("auto");
        displayField.setPrefColumnCount(4);
        Button displayApplyBtn = new Button("Apply");
        displayApplyBtn.setOnAction(e -> {
            try {
                String typed = displayField.getText().trim();
                send("set-display", typed.equalsIgnoreCase("auto") ? Map.of("mode", "auto") : Map.of("index", Integer.parseInt(typed)));
            } catch (NumberFormatException ex) {
                errorLabel.setText("Display must be a number or auto.");
            }
        });

        GridPane grid = new GridPane();
        ColumnConstraints c0 = new ColumnConstraints();
        c0.setMinWidth(110);
        ColumnConstraints c1 = new ColumnConstraints();
        c1.setHgrow(javafx.scene.layout.Priority.ALWAYS);
        c1.setMaxWidth(340);
        grid.getColumnConstraints().addAll(c0, c1);
        grid.setPadding(new Insets(16));
        grid.setHgap(8);
        grid.setVgap(8);
        int r = 0;
        grid.add(agentLabel, 0, r++, 2, 1);
        grid.add(startAgentBtn, 0, r++, 2, 1);
        grid.add(identityLabel, 0, r++, 2, 1);
        grid.add(signInForm, 0, r++, 2, 1);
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
        grid.add(new Label("Tracked:"), 0, r);
        grid.add(trackedLabel, 1, r++);
        grid.add(activeTaskBox, 0, r++, 2, 1);
        grid.add(new Label("My tasks:"), 0, r);
        grid.add(tasksRefreshBtn, 1, r++);
        grid.add(taskList, 0, r++, 2, 1);
        grid.add(tasksNote, 0, r++, 2, 1);
        grid.add(new Label("Break reason:"), 0, r);
        grid.add(breakField, 1, r++);
        grid.add(breakBtn, 0, r);
        grid.add(resumeBtn, 1, r++);
        grid.add(new Label("CPU/RAM:"), 0, r);
        grid.add(collectionLabel, 1, r++);
        grid.add(new Label("Display:"), 0, r);
        grid.add(new javafx.scene.layout.HBox(8, displayField, displayApplyBtn), 1, r++);
        grid.add(screenshotLabel, 0, r++, 2, 1);
        grid.add(monitorLabel, 0, r++, 2, 1);
        grid.add(monitorBtn, 0, r++, 2, 1);
        grid.add(activityLabel, 0, r++, 2, 1);
        grid.add(activityBtn, 0, r++, 2, 1);
        grid.add(appsBtn, 0, r++, 2, 1);
        grid.add(domainsBtn, 0, r++, 2, 1);
        grid.add(shotsBtn, 0, r++, 2, 1);
        grid.add(liveBtn, 0, r++, 2, 1);
        grid.add(connectionLabel, 0, r++, 2, 1);
        grid.add(pendingLabel, 0, r++, 2, 1);
        grid.add(lastUploadLabel, 0, r++, 2, 1);
        grid.add(errorLabel, 0, r++, 2, 1);

        render();
        Timeline ticker = new Timeline(new KeyFrame(Duration.seconds(1), e -> poll()));
        ticker.setCycleCount(Timeline.INDEFINITE);
        ticker.play();
        startAgent(); // no-op when it is already running

        stage.setTitle("KeyRing — employee");
        javafx.scene.control.ScrollPane scroll = new javafx.scene.control.ScrollPane(grid);
        scroll.setFitToWidth(true);
        stage.setScene(new Scene(scroll, 480, 720));
        stage.setOnCloseRequest(e -> {
            Map<String, Object> s = snapshot;
            String msg = CloseMessages.message(Boolean.TRUE.equals(s.get("active")),
                    s.get("sessionId") + ", " + s.get("state"), agentUp,
                    Boolean.TRUE.equals(s.get("recoveryNeeded")));
            if (msg != null) {
                Alert alert = new Alert(Alert.AlertType.INFORMATION, msg,
                        ButtonType.OK, ButtonType.CANCEL);
                alert.setHeaderText("Closing with an open session");
                var choice = alert.showAndWait();
                if (choice.isEmpty() || choice.get() == ButtonType.CANCEL) {
                    e.consume();
                    return;
                }
            }
            Platform.exit();
        });
        stage.show();
    }

    private void startAgent() {
        startAgentBtn.setDisable(true);
        actions.execute(() -> {
            String problem = null;
            try {
                AgentLauncher.startDetached(home);
            } catch (Exception e) {
                problem = e.getMessage();
            }
            String message = problem;
            Platform.runLater(() -> {
                startAgentBtn.setDisable(false);
                if (message != null) {
                    errorLabel.setText("Agent: " + message);
                }
                poll();
            });
        });
    }

    /** Clock in starts the background agent first if it is not running, then clocks in. */
    private void clockIn() {
        busy = true;
        errorLabel.setText(agentUp ? "" : "Starting the agent ...");
        render();
        String workspace = workspaceField.getText();
        Thread t = new Thread(() -> {
            AgentLifecycle.Outcome o = lifecycle.clockIn(workspace);
            Platform.runLater(() -> {
                busy = false;
                errorLabel.setText(o.message());
                poll();
            });
        }, "keyring-clock-in");
        t.setDaemon(true);
        t.start();
    }

    /** Clock out, let this session's evidence upload (bounded), then stop the background agent. Nothing is deleted by stopping. */
    private void clockOut() {
        busy = true;
        errorLabel.setText("Clocking out ...");
        render();
        Thread t = new Thread(() -> {
            AgentLifecycle.Outcome o = lifecycle.clockOut(java.time.Duration.ofSeconds(60),
                    progress -> Platform.runLater(() -> errorLabel.setText(progress)));
            Platform.runLater(() -> {
                busy = false;
                if (o.ok()) {
                    // the agent may be gone, so show the clocked-out state at once instead of a stale "active" snapshot
                    Map<String, Object> cleared = new java.util.LinkedHashMap<>(snapshot);
                    cleared.put("active", false);
                    cleared.put("state", "CLOCKED_OUT");
                    cleared.put("clockOut", System.currentTimeMillis());   // so the elapsed time stops instead of showing "ongoing"
                    snapshot = cleared;
                    agentUp = !o.agentStopped();
                }
                errorLabel.setText(o.message());
                poll();
            });
        }, "keyring-clock-out");
        t.setDaemon(true);
        t.start();
    }

    private void send(String command, Map<String, ?> args) {
        errorLabel.setText("upload".equals(command) ? "Uploading ..." : "");
        actions.execute(() -> {
            String text;
            try {
                AgentClient.Reply reply = agent.call(command, args,
                        "upload".equals(command) ? AgentClient.LONG : AgentClient.QUICK);
                text = (reply.ok() ? "" : "Error: ") + reply.message();
            } catch (Exception e) {
                text = "Error: " + e.getMessage();
            }
            String shown = text;
            Platform.runLater(() -> {
                errorLabel.setText(shown);
                poll();
            });
        });
    }

    /** How to obtain a sign-in. */
    private interface SignIn {
        AuthState obtain(SupabaseConfig config) throws Exception;
    }

    /** Off to on goes through the disclosure; on to off is immediate. */
    private void toggleMonitoring() {
        Object a = snapshot.get("analysis");
        boolean on = a instanceof Map<?, ?> m && Boolean.TRUE.equals(m.get("enabled"));
        if (on) {
            send("monitor-set", Map.of("enabled", false));
            return;
        }
        actions.execute(() -> {
            String text;
            String version;
            try {
                AgentClient.Reply reply = agent.call("monitor-disclosure");
                text = String.valueOf(reply.data().get("text"));
                version = String.valueOf(reply.data().get("version"));
            } catch (Exception e) {
                Platform.runLater(() -> errorLabel.setText("Error: " + e.getMessage()));
                return;
            }
            String shown = text;
            String ver = version;
            Platform.runLater(() -> {
                Alert alert = new Alert(Alert.AlertType.CONFIRMATION, shown, ButtonType.OK, ButtonType.CANCEL);
                alert.setHeaderText("Turn on log monitoring?");
                alert.getDialogPane().setMinWidth(560);
                var choice = alert.showAndWait();
                if (choice.isPresent() && choice.get() == ButtonType.OK) {
                    send("monitor-set", Map.of("enabled", true, "disclosure", ver));
                }
            });
        });
    }

    /**
     * One separate consent per feature (never combined). Off to on shows that feature's own disclosure and sends
     * its version back; Cancel changes nothing; on to off is immediate.
     */
    private void toggleConsent(String key, String disclosureCmd, String setCmd, String title) {
        Object a = snapshot.get("activity");
        boolean on = a instanceof Map<?, ?> m && Boolean.TRUE.equals(m.get(key));
        if (on) {
            send(setCmd, Map.of("enabled", false));
            return;
        }
        actions.execute(() -> {
            String text;
            String version;
            try {
                AgentClient.Reply reply = agent.call(disclosureCmd);
                text = String.valueOf(reply.data().get("text"));
                version = String.valueOf(reply.data().get("version"));
            } catch (Exception e) {
                Platform.runLater(() -> errorLabel.setText("Error: " + e.getMessage()));
                return;
            }
            Platform.runLater(() -> {
                Alert alert = new Alert(Alert.AlertType.CONFIRMATION, text, ButtonType.OK, ButtonType.CANCEL);
                alert.setHeaderText(title);
                alert.getDialogPane().setMinWidth(560);
                var choice = alert.showAndWait();
                if (choice.isPresent() && choice.get() == ButtonType.OK) {
                    send(setCmd, Map.of("enabled", true, "disclosure", version));
                }
            });
        });
    }

    private void runLogin(SignIn method) {
        emailBtn.setDisable(true);
        errorLabel.setText("Signing in ...");
        new Thread(() -> {
            String text;
            try {
                SupabaseConfig config = SupabaseConfig.load();
                AuthState state = method.obtain(config);
                AgentClient.Reply reply = agent.signIn(state);
                text = (reply.ok() ? "" : "Sign-in failed: ") + reply.message();
            } catch (Exception e) {
                text = "Sign-in failed: " + e.getMessage();
            }
            String shown = text;
            Platform.runLater(() -> {
                emailBtn.setDisable(false);
                errorLabel.setText(shown);
                poll();
            });
        }, "keyring-login").start();
    }

    private void poll() {
        if (!polling.compareAndSet(false, true)) {
            return; // previous poll still running
        }
        polls.execute(() -> {
            Map<String, Object> data = null;
            try {
                AgentClient.Reply reply = agent.call("status");
                if (reply.ok()) {
                    data = reply.data();
                }
            } catch (Exception e) {
                // Rendered as "agent not running".
            }
            Map<String, Object> result = data;
            Platform.runLater(() -> {
                agentUp = result != null;
                if (result != null) {
                    snapshot = result;
                }
                polling.set(false);
                render();
            });
        });
    }

    private void render() {
        Map<String, Object> s = snapshot;
        boolean up = agentUp;
        boolean active = Boolean.TRUE.equals(s.get("active"));
        boolean running = "RUNNING".equals(s.get("state"));
        boolean onBreak = "ON_BREAK".equals(s.get("state"));
        boolean needsAck = up && Boolean.TRUE.equals(s.get("recoveryNeeded"));

        if (!displayLoaded && s.get("displayIndex") instanceof Number selected) {
            displayLoaded = true; // once, so typing is never overwritten
            displayField.setText(selected.intValue() < 0 ? "auto" : String.valueOf(selected.intValue()));
        }
        agentLabel.setText(up ? "Agent: running" : "Agent: not running (values may be stale)");
        show(startAgentBtn, !up);
        show(signInForm, !Boolean.TRUE.equals(s.get("signedIn")));
        identityLabel.setText(Boolean.TRUE.equals(s.get("signedIn"))
                ? "Signed in: " + s.get("identity") : "Not signed in (local-only sessions)");
        membershipLabel.setText(s.get("memberships") == null
                ? "Workspaces: sign in to verify membership"
                : "Workspaces: " + s.get("memberships"));
        connectionLabel.setText("Connection: " + text(s, "connection"));
        stateLabel.setText(text(s, "state") + (active ? " (open)" : "")
                + (s.get("sessionId") instanceof String id ? " · " + shortId(id) : ""));
        if (s.get("clockIn") instanceof Number in) {
            boolean ongoing = !(s.get("clockOut") instanceof Number);
            long end = ongoing ? Instant.now().toEpochMilli()
                    : ((Number) s.get("clockOut")).longValue();
            long secs = (end - in.longValue()) / 1000;
            elapsedLabel.setText(String.format("%d:%02d:%02d%s", secs / 3600,
                    (secs % 3600) / 60, secs % 60, ongoing ? " (ongoing)" : " (final)"));
        } else {
            elapsedLabel.setText("—");
        }
        String note = Boolean.TRUE.equals(s.get("collectorActive")) && up
                ? "collector running" : "collector not running";
        if (s.get("collectorError") != null) {
            note += " [! " + s.get("collectorError") + "]";
        }
        collectionLabel.setText(running && !needsAck && up
                ? "sampling · last " + text(s, "lastSample") + " · " + note
                : "paused · " + note);
        StringBuilder others = new StringBuilder();
        if (s.get("collectors") instanceof Map<?, ?> m) {
            m.forEach((kind, state) -> others.append('\n').append(kind).append(": ").append(state));
        }
        screenshotLabel.setText("Screenshots: " + text(s, "screenshotProvider")
                + (s.get("screenshotState") == null ? "" : " · capture " + text(s, "screenshotState")
                + (s.get("screenshotDetail") == null ? "" : " (" + text(s, "screenshotDetail") + ")"))
                + " · last " + text(s, "lastCapture") + others);
        monitorLabel.setText(monitoringText(s));
        boolean monitoringOn = s.get("analysis") instanceof Map<?, ?> an && Boolean.TRUE.equals(an.get("enabled"));
        monitorBtn.setText(monitoringOn ? "Turn off log monitoring" : "Turn on log monitoring…");
        monitorBtn.setDisable(!up);
        Map<?, ?> act = s.get("activity") instanceof Map<?, ?> am ? am : Map.of();
        boolean idleOn = Boolean.TRUE.equals(act.get("enabled"));
        boolean appsOn = Boolean.TRUE.equals(act.get("appsEnabled"));
        activityBtn.setText(idleOn ? "Turn off activity monitoring" : "Turn on activity monitoring…");
        appsBtn.setText(appsOn ? "Turn off application monitoring" : "Turn on application monitoring…");
        activityBtn.setDisable(!up);
        appsBtn.setDisable(!up);
        boolean domainsOn = Boolean.TRUE.equals(act.get("domainsEnabled"));
        domainsBtn.setText(domainsOn ? "Turn off browser domain monitoring" : "Turn on browser domain monitoring…");
        domainsBtn.setDisable(!up);
        boolean shotsOn = Boolean.TRUE.equals(act.get("screenshotsEnabled"));
        boolean shotsRenew = !shotsOn && Boolean.TRUE.equals(act.get("screenshotsRenewal"));
        shotsBtn.setText(shotsOn ? "Turn off screenshots" : shotsRenew ? "Review and re-acknowledge screenshots…" : "Turn on screenshots…");
        shotsBtn.setDisable(!up);
        boolean liveOn = Boolean.TRUE.equals(act.get("liveEnabled"));
        boolean liveRenew = !liveOn && Boolean.TRUE.equals(act.get("liveRenewal"));
        liveBtn.setText(liveOn ? "Turn off live updates" : liveRenew ? "Review and re-acknowledge live updates…" : "Turn on live updates…");
        liveBtn.setDisable(!up);
        activityLabel.setText(up ? "Activity: " + (idleOn ? "ON" : "OFF") + " · Applications: " + (appsOn ? "ON" : "OFF")
                + " · Browser domains: " + (domainsOn ? "ON" : "OFF") + " · Screenshots: " + (shotsOn ? "ON" : shotsRenew ? "OFF (needs your renewed acknowledgment; the old opt-in is not honoured)" : "OFF")
                + (act.get("reason") == null ? "" : " · " + act.get("reason"))
                + (s.get("lastRating") == null ? "" : "\n" + s.get("lastRating"))
                : "Activity and application monitoring: unknown (agent not running)");
        pendingLabel.setText(s.get("evidenceError") != null
                ? "Local evidence unreadable: " + s.get("evidenceError")
                : "Pending uploads: " + text(s, "pendingSessions") + " sessions · "
                + text(s, "samplesPending") + " samples · " + text(s, "shotsPending") + "/"
                + text(s, "shotsTotal") + " shots · " + text(s, "storageBytes") + "/"
                + text(s, "storageMaxBytes") + " bytes");
        String sync = s.get("sync") instanceof Map<?, ?> m
                ? "Sync: " + m.get("state") + " - " + m.get("detail") + " · " : "";
        lastUploadLabel.setText(sync + "Upload: " + text(s, "uploadState")
                + (s.get("sessionUpload") == null ? "" : " · session: " + s.get("sessionUpload"))
                + " · last " + (s.get("lastUpload") == null ? "n/a" : s.get("lastUpload"))
                + (s.get("lastFailure") == null ? "" : " · FAILED: " + s.get("lastFailure"))
                + (s.get("nextAction") == null ? "" : " · Next: " + s.get("nextAction")));

        renderTasks(s, up);
        trackedLabel.setText(TaskView.trackedText(s.get("tracked") instanceof Map<?, ?> t ? t : null));
        clockInBtn.setDisable(busy || active);                 // enabled even when the agent is down: Clock in starts it
        clockOutBtn.setDisable(busy || !up || !active);
        breakBtn.setDisable(!up || !running);
        resumeBtn.setDisable(!up || !onBreak);
        uploadBtn.setDisable(!up);
        workspaceField.setDisable(active);
        show(recoverBtn, needsAck);
        String warn = needsAck
                ? "Session interrupted: collection PAUSED. " + s.get("recovery")
                : !up && active ? "WARNING: the agent is not running; this interval is not "
                + "recorded coverage." : "";
        warnLabel.setText(warn);
        show(warnLabel, !warn.isEmpty());
    }

    // ---- assigned tasks: the list, the detail window, start and stop ----

    private boolean isOn(Map<String, Object> task) {
        return snapshot.get("activeTask") instanceof Map<?, ?> a && String.valueOf(task.get("taskId")).equals(String.valueOf(a.get("taskId")));
    }

    /** The banner of the task that is on, the list's refresh, and the periodic reload. */
    private void renderTasks(Map<String, Object> s, boolean up) {
        Map<?, ?> on = s.get("activeTask") instanceof Map<?, ?> a ? a : null;
        show(activeTaskBox, on != null);
        if (on != null) {
            Object title = on.get("title");
            activeTaskLabel.setText("Task on now: " + (title == null ? on.get("taskId") : title) + " · "
                    + TaskView.elapsed(on.get("trackedMs") instanceof Number n ? n.longValue() : 0));
            activeTaskStopBtn.setDisable(!up || taskBusy);
        }
        String shown = on == null ? "" : String.valueOf(on.get("taskId"));
        if (!shown.equals(activeTaskShown)) {
            activeTaskShown = shown;
            taskList.refresh(); // the "on now" mark
        }
        boolean signedIn = Boolean.TRUE.equals(s.get("signedIn"));
        tasksRefreshBtn.setDisable(!up || tasksLoading);
        if (!signedIn) {
            taskRows.clear();
            tasksNote.setText("Sign in to see the tasks assigned to you.");
            lastTasksRefresh = 0;
        } else if (up && !tasksLoading && System.currentTimeMillis() - lastTasksRefresh > 60_000) {
            refreshTasks();
        }
    }

    private void refreshTasks() {
        if (tasksLoading || !agentUp) {
            return;
        }
        tasksLoading = true;
        lastTasksRefresh = System.currentTimeMillis();
        tasksRefreshBtn.setDisable(true);
        if (taskRows.isEmpty()) {
            tasksNote.setText("Loading your tasks ...");
        }
        actions.execute(() -> {
            AgentClient.Reply reply = null;
            String problem = null;
            try {
                reply = agent.call("tasks", Map.of(), AgentClient.LONG);
            } catch (Exception e) {
                problem = e.getMessage();
            }
            AgentClient.Reply r = reply;
            String p = problem;
            Platform.runLater(() -> {
                tasksLoading = false;
                tasksRefreshBtn.setDisable(false);
                if (r == null) {
                    tasksNote.setText("Tasks: " + p);
                } else if (!r.ok()) {
                    tasksNote.setText(r.message());
                } else {
                    List<Map<String, Object>> rows = new java.util.ArrayList<>();
                    if (r.data().get("tasks") instanceof List<?> l) {
                        for (Object o : l) {
                            if (o instanceof Map<?, ?> m) {
                                @SuppressWarnings("unchecked") Map<String, Object> row = (Map<String, Object>) m;
                                rows.add(row);
                            }
                        }
                    }
                    taskRows.setAll(rows);
                    tasksNote.setText(r.message());
                }
            });
        });
    }

    /** Clicking a task opens it: the whole task, the time on it, and Start / Stop. */
    private void openTask(Map<String, Object> row) {
        String id = String.valueOf(row.get("taskId"));
        actions.execute(() -> {
            AgentClient.Reply reply = null;
            String problem = null;
            try {
                reply = agent.call("task-detail", Map.of("taskId", id), AgentClient.LONG);
            } catch (Exception e) {
                problem = e.getMessage();
            }
            AgentClient.Reply r = reply;
            String p = problem;
            Platform.runLater(() -> showTask(row, r, p));
        });
    }

    private void showTask(Map<String, Object> row, AgentClient.Reply reply, String problem) {
        if (taskStage != null) {
            taskStage.close();
        }
        String id = String.valueOf(row.get("taskId"));
        ZoneId zone = ZoneId.systemDefault();
        Map<String, Object> data = reply != null && reply.ok() ? reply.data() : Map.of();
        String loadProblem = reply == null ? problem : reply.ok() ? null : reply.message();

        TextArea body = new TextArea();
        body.setEditable(false);   // task text is somebody else's words: shown as text, never as markup
        body.setWrapText(true);
        body.setPrefRowCount(16);
        Label timeLabel = wrapped();
        Label hint = wrapped();
        Label feedback = wrapped();
        Button action = new Button();
        Button close = new Button("Close");
        Map<String, Object>[] fetched = new Map[] {data};
        long[] fetchedAt = {System.currentTimeMillis()};

        Runnable fill = () -> {
            Map<?, ?> task = fetched[0].get("task") instanceof Map<?, ?> t ? t : null;
            body.setText(task != null ? TaskView.detailText(task, zone, Instant.now())
                    : row.get("title") + "\n\n" + TaskView.stateText(row.get("state")) + "\n\nThe details could not be loaded: " + loadProblem);
        };
        Runnable tick = () -> {
            Map<?, ?> mine = fetched[0].get("thisSession") instanceof Map<?, ?> m ? m : null;
            Map<String, Object> shown = new java.util.LinkedHashMap<>();
            long base = mine != null && mine.get("trackedMs") instanceof Number n ? n.longValue() : 0;
            boolean running = isOn(row);
            shown.put("trackedMs", running ? base + (System.currentTimeMillis() - fetchedAt[0]) : base);
            shown.put("running", running);
            timeLabel.setText(TaskView.timeText(shown, fetched[0].get("serverTime") instanceof Map<?, ?> st ? st : null));
            Map<?, ?> active = snapshot.get("activeTask") instanceof Map<?, ?> a ? a : null;
            TaskView.Control c = TaskView.control(row, active, snapshot, agentUp, taskBusy);
            action.setText(c.label());
            action.setDisable(!c.enabled());
            hint.setText(c.hint());
        };
        Runnable reload = () -> actions.execute(() -> {
            try {
                AgentClient.Reply again = agent.call("task-detail", Map.of("taskId", id), AgentClient.LONG);
                if (again.ok()) {
                    Platform.runLater(() -> {
                        fetched[0] = again.data();
                        fetchedAt[0] = System.currentTimeMillis();
                        fill.run();
                    });
                }
            } catch (Exception ignored) {
                // the figures stay as they were
            }
        });
        action.setOnAction(e -> taskAction(row, isOn(row), feedback, reload));
        close.setOnAction(e -> taskStage.close());
        fill.run();
        tick.run();
        Timeline clock = new Timeline(new KeyFrame(Duration.seconds(1), e -> tick.run()));
        clock.setCycleCount(Timeline.INDEFINITE);
        clock.play();

        Label title = new Label(String.valueOf(row.get("title")));
        title.setStyle("-fx-font-size: 16px; -fx-font-weight: bold;");
        title.setWrapText(true);
        Label where = new Label(row.get("workspaceName") + " · " + TaskView.stateText(row.get("state")));
        VBox box = new VBox(8, title, where, body, timeLabel, new HBox(8, action, close), hint, feedback);
        box.setPadding(new Insets(14));
        taskStage = new Stage();
        taskStage.setTitle("Task — " + row.get("title"));
        taskStage.setScene(new Scene(box, 560, 640));
        taskStage.setOnHidden(e -> clock.stop());
        taskStage.show();
    }

    /** Starts or stops the timer of one task (null row: the task that is on). Starting clocks the person in first when they are not. */
    private void taskAction(Map<String, Object> row, boolean stop, Label feedback, Runnable reload) {
        if (taskBusy) {
            return;
        }
        taskBusy = true;
        String working = stop ? "Stopping the task ..." : "Starting the task ...";
        errorLabel.setText(working);
        if (feedback != null) {
            feedback.setText(working);
        }
        String id = row == null ? null : String.valueOf(row.get("taskId"));
        actions.execute(() -> {
            String text;
            try {
                AgentClient.Reply reply = stop ? agent.call("task-stop", Map.of(), AgentClient.QUICK)
                        : agent.call("task-start", Collections.singletonMap("taskId", id), AgentClient.QUICK);
                text = (reply.ok() ? "" : "Could not do that: ") + reply.message();
            } catch (Exception e) {
                text = "Could not do that: " + e.getMessage();
            }
            String message = text;
            Platform.runLater(() -> {
                taskBusy = false;
                errorLabel.setText(message);
                if (feedback != null) {
                    feedback.setText(message);
                }
                poll();
                refreshTasks();
                if (reload != null) {
                    reload.run();
                }
            });
        });
    }

    /** Whether monitoring is active, why not, and the latest findings. No log content is shown. */
    private static String monitoringText(Map<String, Object> s) {
        if (!(s.get("analysis") instanceof Map<?, ?> a)) {
            return "Log monitoring: unknown (agent not running)";
        }
        if (!Boolean.TRUE.equals(a.get("enabled"))) {
            return "Log monitoring: OFF. Nothing is read.";
        }
        StringBuilder sb = new StringBuilder("Log monitoring: ON · " + a.get("state") + " (" + a.get("reason") + ")");
        if (a.get("sources") instanceof Map<?, ?> src) {
            src.forEach((id, st) -> sb.append("\n  ").append(id).append(": ").append(((Map<?, ?>) st).get("state")));
        }
        sb.append("\n  ").append(a.get("eventsProcessed")).append(" events · ")
                .append(a.get("droppedEvents")).append(" dropped · coverage ")
                .append(a.get("coverageRatio") instanceof Number c ? Math.round(c.doubleValue() * 1000) / 10.0 + "%" : "n/a");
        if (a.get("findings") instanceof java.util.List<?> fs) {
            if (fs.isEmpty()) {
                sb.append("\n  No findings (device logs only; no productivity assessment).");
            }
            fs.stream().limit(2).forEach(f -> sb.append("\n  • ").append(((Map<?, ?>) f).get("explanation")));
        }
        if (a.get("error") != null) {
            sb.append("\n  Problem: ").append(a.get("error")).append(" → ").append(a.get("nextAction"));
        }
        return sb.toString();
    }

    private static void show(javafx.scene.Node node, boolean visible) {
        node.setVisible(visible);
        node.setManaged(visible);
    }

    private static Label wrapped() {
        Label l = new Label();
        l.setWrapText(true);
        return l;
    }

    private static String text(Map<String, Object> s, String key) {
        Object v = s.get(key);
        return v == null ? "—" : v.toString();
    }

    private static String shortId(String id) {
        return id.length() > 13 ? id.substring(0, 13) + "…" : id;
    }

    private static ExecutorService daemonPool(String name) {
        return Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, name);
            t.setDaemon(true);
            return t;
        });
    }

    public static void main(String[] args) {
        launch(args);
    }
}
