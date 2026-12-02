package com.keyring.auth;

import java.util.Objects;

/** Resolved employee binding for the logged-in user in one workspace. */
public final class Membership {
    private final String employeeId;
    private final String tenantId;
    private final String workspaceId;
    private final String workspaceCode;
    private final String workspaceName;
    private final String email;

    public Membership(String employeeId, String tenantId, String workspaceId,
                      String workspaceCode, String workspaceName, String email) {
        this.employeeId = Objects.requireNonNull(employeeId);
        this.tenantId = Objects.requireNonNull(tenantId);
        this.workspaceId = Objects.requireNonNull(workspaceId);
        this.workspaceCode = Objects.requireNonNull(workspaceCode);
        this.workspaceName = workspaceName;
        this.email = email;
    }

    public String employeeId() { return employeeId; }
    public String tenantId() { return tenantId; }
    public String workspaceId() { return workspaceId; }
    public String workspaceCode() { return workspaceCode; }
    public String workspaceName() { return workspaceName; }
    public String email() { return email; }

    @Override
    public String toString() {
        return workspaceCode + " (employee " + employeeId + ", tenant " + tenantId + ")";
    }
}
