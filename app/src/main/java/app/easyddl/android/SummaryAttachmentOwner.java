package app.easyddl.android;

/** Evidence for routing one document-picker result after Android recreates the host. */
record SummaryAttachmentOwner(long id, String assignment) {
    static SummaryAttachmentOwner identified(long id, String assignment) {
        return id >= 0 && assignment != null && !assignment.isBlank()
                ? new SummaryAttachmentOwner(id, assignment) : null;
    }

    boolean matches(long currentId, String currentAssignment, boolean editable) {
        return editable && id == currentId && assignment.equals(currentAssignment);
    }
}
