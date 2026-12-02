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
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextField;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.util.Duration;

import java.nio.file.Path;
import java.time.Instant;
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
    private Label connectionLabel;
    private Label pendingLabel;
    private Label lastUploadLabel;
    private Label errorLabel;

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
        connectionLabel = wrapped();
        pendingLabel = wrapped();
        lastUploadLabel = wrapped();
        errorLabel = wrapped();

        clockInBtn.setOnAction(e -> send("clock-in",
                Collections.singletonMap("workspace", workspaceField.getText())));
        clockOutBtn.setOnAction(e -> send("clock-out", Map.of()));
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
        displayField = new TextField("0");
        displayField.setPrefColumnCount(4);
        Button displayApplyBtn = new Button("Apply");
        displayApplyBtn.setOnAction(e -> {
            try {
                send("set-display", Map.of("index",
                        Integer.parseInt(displayField.getText().trim())));
            } catch (NumberFormatException ex) {
                errorLabel.setText("Display must be a number.");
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
        grid.add(new Label("Break reason:"), 0, r);
        grid.add(breakField, 1, r++);
        grid.add(breakBtn, 0, r);
        grid.add(resumeBtn, 1, r++);
        grid.add(new Label("CPU/RAM:"), 0, r);
        grid.add(collectionLabel, 1, r++);
        grid.add(new Label("Display:"), 0, r);
        grid.add(new javafx.scene.layout.HBox(8, displayField, displayApplyBtn), 1, r++);
        grid.add(screenshotLabel, 0, r++, 2, 1);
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
            displayField.setText(String.valueOf(selected.intValue()));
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
                + " · last " + text(s, "lastCapture") + others);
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

        clockInBtn.setDisable(!up || active);
        clockOutBtn.setDisable(!up || !active);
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
