package com.keyring.tasks;

import static org.junit.jupiter.api.Assertions.*;

import com.keyring.auth.Membership;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TaskBoardTest {
    static TaskBoard.Item item(String state, String status, boolean archived) {
        return new TaskBoard.Item("t", "T", "w", "WS", "W", state, null, 0, "medium", null, status, archived, List.of());
    }

    @Test
    void aTaskCanBeStartedOnlyWhileItIsWaitingForWorkAndTheWorkspaceIsOpen() {
        assertTrue(item("assigned", "todo", false).startable());
        assertTrue(item("changes_requested", "in_progress", false).startable());
        assertFalse(item("assigned", "on_hold", false).startable(), "put On hold by an Admin");
        assertFalse(item("assigned", "in_review", false).startable());
        assertFalse(item("assigned", "completed", false).startable(), "marked Completed by an Admin before any delivery");
        assertFalse(item("submitted", "in_review", false).startable());
        assertFalse(item("accepted", "completed", false).startable());
        assertFalse(item("assigned", "todo", true).startable(), "an archived workspace is read-only");
        assertTrue(item("assigned", null, false).startable(), "a server without statuses: only the delivery state decides");
        assertFalse(item("accepted", null, false).startable());
    }

    @Test
    void theListCarriesStatusArchivedAndEveryAssignee() throws Exception {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("task_id", "t1"); row.put("title", "Shared"); row.put("state", "assigned"); row.put("status", "on_hold"); row.put("revision_count", 0);
        row.put("workspace_archived", true);
        row.put("assignees", List.of(Map.of("id", "e1", "email", "a@example.test"), Map.of("id", "e2", "email", "b@example.test")));
        Map<String, Object> old = new LinkedHashMap<>();   // a row from a server that has none of the new columns
        old.put("task_id", "t2"); old.put("title", "Old"); old.put("state", "assigned"); old.put("revision_count", 0);
        TaskBoard b = new TaskBoard(new TaskBoard.Remote() {
            @Override public List<Map<String, Object>> list(String w, String e) { return List.of(row, old); }
            @Override public Map<String, Object> detail(String id) throws IOException { throw new IOException("x"); }
            @Override public Map<String, Object> time(String id) throws IOException { throw new IOException("x"); }
        });
        TaskBoard.Listing l = b.refresh(List.of(new Membership("emp", "ten", "w", "WS", "W", "me@example.test")));
        TaskBoard.Item shared = l.items().get(0), legacy = l.items().get(1);
        assertEquals("on_hold", shared.status());
        assertTrue(shared.workspaceArchived());
        assertEquals(List.of("a@example.test", "b@example.test"), shared.assignees());
        assertNull(legacy.status());
        assertFalse(legacy.workspaceArchived());
        assertEquals(List.of(), legacy.assignees());
        assertTrue(legacy.startable(), "an older server's task still starts by its delivery state");
        assertFalse(shared.startable());
        assertEquals(List.of("a@example.test", "b@example.test"), l.toMaps().get(0).get("assignees"));
    }

    @Test
    void emailsToleratesAnythingTheServerSends() {
        assertEquals(List.of(), TaskBoard.emails(null));
        assertEquals(List.of(), TaskBoard.emails("nope"));
        assertEquals(List.of("x@y.z"), TaskBoard.emails(List.of(Map.of("email", "x@y.z"), "junk", Map.of("id", "no email"))));
    }
}
