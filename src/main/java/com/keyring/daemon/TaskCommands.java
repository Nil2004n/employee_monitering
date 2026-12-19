package com.keyring.daemon;

import com.keyring.agent.AgentException;
import com.keyring.agent.AgentService;
import com.keyring.agent.Session;
import com.keyring.auth.Membership;
import com.keyring.tasks.TaskBoard;
import com.keyring.tasks.TaskTime;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The agent's answers to the window about assigned tasks: the list, one task in full, start and stop. The rules live here, not in the window:
 * a task can be started only while it is waiting for work, only for the workspace the person is clocked in to (and starting one clocks them in first
 * when they are not), only with no other task on, and never on a break. Nothing here talks to the server except the three read-only task functions.
 */
final class TaskCommands {
    private final AgentService agent;
    private final TaskBoard board;
    private final Supplier<List<Membership>> memberships; // empty when signed out
    private final Function<String, String> employeeFor;     // workspace code -> this person's employee id (null when signed out)
    private final Runnable clockedIn;                      // wakes the collectors, exactly as a plain clock-in does

    TaskCommands(AgentService agent, TaskBoard board, Supplier<List<Membership>> memberships,
                 Function<String, String> employeeFor, Runnable clockedIn) {
        this.agent = agent;
        this.board = board;
        this.memberships = memberships;
        this.employeeFor = employeeFor;
        this.clockedIn = clockedIn;
    }

    Map<String, Object> list() throws IOException {
        List<Membership> mine = memberships.get();
        if (mine.isEmpty()) {
            return fail(2, "sign in first: your tasks come from your workspaces");
        }
        TaskBoard.Listing l = board.refresh(mine);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("tasks", l.toMaps());
        data.put("stale", l.stale());
        data.put("problem", l.problem());
        data.put("active", activeTask(agent.status()));
        String msg = l.stale() ? "could not reach the server; showing the last list (" + l.problem() + ")"
                : l.items().size() + " task" + (l.items().size() == 1 ? "" : "s");
        return ok(msg, data);
    }

    Map<String, Object> detail(String taskId) throws IOException {
        String id = id(taskId);
        if (id == null) {
            return fail(2, "not a task id");
        }
        Map<String, Object> task;
        try {
            task = board.detail(id);
        } catch (IOException e) {
            return fail(4, "could not load the task: " + e.getMessage());
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("task", task);
        try {
            data.put("serverTime", board.time(id)); // what the server has already read; absent when it cannot answer
        } catch (IOException e) {
            data.put("serverTime", null);
        }
        Session s = agent.status();
        TaskTime.Active on = s.isActive() ? TaskTime.active(s.events()) : null;
        Map<String, Object> mine = new LinkedHashMap<>();
        mine.put("trackedMs", s.isActive() ? TaskTime.trackedMillis(s.events(), id, System.currentTimeMillis()) : 0L);
        mine.put("running", on != null && on.taskId().equals(id));
        mine.put("startedAt", on != null && on.taskId().equals(id) ? on.startedAtEpochMilli() : null);
        data.put("thisSession", mine);
        data.put("active", activeTask(s));
        TaskBoard.Item asItem = resolve(id, task);
        data.put("startable", asItem != null && asItem.startable());
        return ok("task", data);
    }

    Map<String, Object> start(String taskId) throws IOException {
        String id = id(taskId);
        if (id == null) {
            return fail(2, "not a task id");
        }
        TaskBoard.Item item = resolve(id, null);
        if (item == null) {
            return fail(2, "this task is not in your list: refresh the list and try again");
        }
        if (item.workspaceArchived()) {
            return fail(2, "the workspace of this task is archived: it is read-only, so no time can be recorded on its tasks");
        }
        if (!item.startable()) {
            String what = item.status() != null && !"todo".equals(item.status()) && !"in_progress".equals(item.status()) ? item.status() : item.state();
            return fail(2, "this task is " + what.replace('_', ' ') + ": time can only be recorded on a task that is waiting for work (To do or In progress)");
        }
        try {
            Session s = agent.status();
            boolean clocked = false;
            if (s.isActive()) {
                if (s.state() == com.keyring.agent.SessionState.ON_BREAK) {
                    return fail(2, "you are on a break: resume first, then start the task");
                }
                if (!s.workspaceCode().equals(item.workspaceCode())) {
                    return fail(2, "you are clocked in to workspace " + s.workspaceCode() + ", but this task belongs to "
                            + item.workspaceCode() + ": clock out first");
                }
                TaskTime.Active on = TaskTime.active(s.events());
                if (on != null) { // checked here too so the message can name the task
                    TaskBoard.Item cur = board.find(on.taskId());
                    return fail(2, on.taskId().equals(id) ? "this task is already on"
                            : "another task is already on (" + (cur == null ? on.taskId() : cur.title()) + "): stop it before starting a different one");
                }
            } else {
                agent.clockIn(item.workspaceCode(), employeeFor.apply(item.workspaceCode()));
                clockedIn.run();
                clocked = true;
            }
            agent.startTask(id);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("active", activeTask(agent.status()));
            data.put("clockedIn", clocked);
            return ok((clocked ? "clocked in and " : "") + "started task: " + item.title(), data);
        } catch (AgentException e) {
            return fail(2, e.getMessage());
        }
    }

    Map<String, Object> stop() throws IOException {
        try {
            Session before = agent.status();
            TaskTime.Active on = before.isActive() ? TaskTime.active(before.events()) : null;
            Session s = agent.stopTask();
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("taskId", on == null ? null : on.taskId());
            data.put("trackedMs", on == null ? 0L : TaskTime.trackedMillis(s.events(), on.taskId(), System.currentTimeMillis()));
            data.put("active", null);
            TaskBoard.Item item = on == null ? null : board.find(on.taskId());
            return ok("stopped task" + (item == null ? "" : ": " + item.title()), data);
        } catch (AgentException e) {
            return fail(2, e.getMessage());
        }
    }

    /** The task that is on right now, for the status line of every client; null when none is. */
    Map<String, Object> activeTask(Session s) {
        TaskTime.Active on = s.isActive() ? TaskTime.active(s.events()) : null;
        if (on == null) {
            return null;
        }
        TaskBoard.Item item = board.find(on.taskId());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("taskId", on.taskId());
        m.put("title", item == null ? null : item.title());
        m.put("startedAt", on.startedAtEpochMilli());
        m.put("trackedMs", TaskTime.trackedMillis(s.events(), on.taskId(), System.currentTimeMillis()));
        return m;
    }

    /** The task as the start rules need it: from the list, or built from its detail when the list does not hold it. Null when it is not this person's. */
    private TaskBoard.Item resolve(String id, Map<String, Object> knownDetail) {
        TaskBoard.Item item = board.find(id);
        if (item != null) {
            return item;
        }
        try {
            Map<String, Object> d = knownDetail != null ? knownDetail : board.detail(id);
            if (!Boolean.TRUE.equals(d.get("is_assignee"))) {
                return null;
            }
            for (Membership m : memberships.get()) {
                if (m.workspaceId().equals(String.valueOf(d.get("workspace_id")))) {
                    return new TaskBoard.Item(id, String.valueOf(d.get("title")), m.workspaceId(), m.workspaceCode(), m.workspaceName(),
                            String.valueOf(d.get("state")), d.get("deadline") == null ? null : String.valueOf(d.get("deadline")),
                            d.get("revision_count") instanceof Number n ? n.intValue() : 0,
                            d.get("priority") == null ? null : String.valueOf(d.get("priority")),
                            d.get("estimated_hours") == null ? null : String.valueOf(d.get("estimated_hours")),
                            d.get("status") == null ? null : String.valueOf(d.get("status")),
                            Boolean.TRUE.equals(d.get("workspace_archived")), TaskBoard.emails(d.get("assignees")));
                }
            }
        } catch (IOException e) {
            return null;
        }
        return null;
    }

    private static String id(String taskId) {
        try {
            return UUID.fromString(taskId == null ? "" : taskId.trim()).toString();
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    static Map<String, Object> ok(String message, Map<String, ?> data) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ok", true);
        m.put("code", 0);
        m.put("message", message);
        m.put("data", data);
        return m;
    }

    static Map<String, Object> fail(int code, String message) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ok", false);
        m.put("code", code);
        m.put("message", message);
        return m;
    }
}
