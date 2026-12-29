package app.easyddl.core;

/** A notification listener may be offered another profile's notification by the OS.
 * Only the application's current user is in the existing source authorization scope. */
public final class NotificationProfilePolicy {
    private NotificationProfilePolicy() {}

    public static boolean local(Object currentUser, Object postedUser) {
        return currentUser != null && postedUser != null && currentUser.equals(postedUser);
    }
}
