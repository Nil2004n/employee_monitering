package com.keyring.tasks;

import com.keyring.auth.Membership;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The signed-in person's assigned tasks, as the agent knows them. The database decides which tasks are theirs ({@code task_list} answers only for a
 * workspace they belong to, and a task is returned to its assignee); this class asks, remembers the last answer so the window still has a list when the
 * network is down, and answers "which task is this?" when the person starts one. It never writes anything to the server.
 */
public final class TaskBoard {

    /** The server side: three database functions. Implemented over HTTP in production and by a fake in tests. */
    public interface Remote {
        /** Rows of {@code task_list} for one workspace, restricted to this employee. */
        List<Map<String, Object>> list(String workspaceId, String employeeId) throws IOException;

        /** {@code task_detail}: instructions, deadline, state, every revision with its review and feedback. */
        Map<String, Object> detail(String taskId) throws IOException;

        /** {@code task_time_summary}: the time the server has already read for this task. */
        Map<String, Object> time(String taskId) throws IOException;
    }

    /** One task in the list. */
    public record Item(String taskId, String title, String workspaceId, String workspaceCode, String workspaceName,
                       String state, String deadline, int revisionCount, String priority, String estimatedHours,
                       String status, boolean workspaceArchived, List<String> assignees) {
        /**
         * Work can be recorded on a task that is waiting for work or for changes (delivery state), that the Owner or an Admin has not put On hold, In review or Completed
         * (board status), in a workspace that is not archived. A server that has no statuses yet sends none, and then only the delivery state decides.
         */
        public boolean startable() {
            boolean open = "assigned".equals(state) || "changes_requested".equals(state);
            boolean statusOk = status == null || "todo".equals(status) || "in_progress".equals(status);
            return open && statusOk && !workspaceArchived;
        }

        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("taskId", taskId);
            m.put("title", title);
            m.put("workspaceId", workspaceId);
            m.put("workspaceCode", workspaceCode);
            m.put("workspaceName", workspaceName);
            m.put("state", state);
            m.put("deadline", deadline);
            m.put("revisionCount", revisionCount);
            m.put("priority", priority);
            m.put("estimatedHours", estimatedHours);
            m.put("status", status);
            m.put("workspaceArchived", workspaceArchived);
            m.put("assignees", assignees);
            m.put("startable", startable());
            return m;
        }
    }

    /** The answer to a refresh: the tasks, whether they are the remembered ones, and what went wrong (null when nothing did). */
    public record Listing(List<Item> items, boolean stale, String problem) {
        public List<Map<String, Object>> toMaps() {
            List<Map<String, Object>> out = new ArrayList<>();
            for (Item i : items) {
                out.add(i.toMap());
            }
            return out;
        }
    }

    private final Remote remote;
    private volatile List<Item> last = List.of();

    public TaskBoard(Remote remote) {
        this.remote = remote;
    }

    /** Asks the server for the tasks of every workspace the person belongs to. A workspace that fails is reported; the others still show. */
    public Listing refresh(List<Membership> memberships) {
        List<Item> found = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        int asked = 0;
        for (Membership m : memberships) {
            asked++;
            try {
                for (Map<String, Object> row : remote.list(m.workspaceId(), m.employeeId())) {
                    found.add(new Item(str(row, "task_id"), str(row, "title"), m.workspaceId(), m.workspaceCode(), m.workspaceName(),
                            str(row, "state"), str(row, "deadline"), (int) num(row.get("revision_count")), str(row, "priority"), str(row, "estimated_hours"),
                            str(row, "status"), Boolean.TRUE.equals(row.get("workspace_archived")), emails(row.get("assignees"))));
                }
            } catch (IOException e) {
                problems.add(m.workspaceName() + ": " + e.getMessage());
            }
        }
        if (asked > 0 && problems.size() == asked) { // nothing could be asked: keep showing what was last known, and say so
            return new Listing(last, true, String.join("; ", problems));
        }
        last = List.copyOf(found);
        return new Listing(last, false, problems.isEmpty() ? null : String.join("; ", problems));
    }

    /** The remembered task with this id, or null. */
    public Item find(String taskId) {
        for (Item i : last) {
            if (i.taskId().equals(taskId)) {
                return i;
            }
        }
        return null;
    }

    public List<Item> items() {
        return last;
    }

    public Map<String, Object> detail(String taskId) throws IOException {
        return remote.detail(taskId);
    }

    public Map<String, Object> time(String taskId) throws IOException {
        return remote.time(taskId);
    }

    /** The e-mail addresses in an {@code assignees} array of {@code {id, email}} objects (empty when the server sends none). */
    public static List<String> emails(Object assignees) {
        List<String> out = new ArrayList<>();
        if (assignees instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Map<?, ?> m && m.get("email") != null) {
                    out.add(String.valueOf(m.get("email")));
                }
            }
        }
        return out;
    }

    private static String str(Map<String, Object> m, String k) {
        Object v = m.get(k);
        return v == null ? null : String.valueOf(v);
    }

    private static long num(Object v) {
        return v instanceof Number n ? n.longValue() : 0;
    }
}
