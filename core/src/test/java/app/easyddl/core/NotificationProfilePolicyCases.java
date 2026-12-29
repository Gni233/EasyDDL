package app.easyddl.core;

public final class NotificationProfilePolicyCases {
    private record User(int profile) {}

    public static void main(String[] args) {
        var self = new User(0);
        if (!NotificationProfilePolicy.local(self, new User(0))) throw new AssertionError("same user must be allowed");
        if (NotificationProfilePolicy.local(self, new User(10))) throw new AssertionError("different profile must be rejected");
        if (NotificationProfilePolicy.local(self, null) || NotificationProfilePolicy.local(null, self)
                || NotificationProfilePolicy.local(null, null)) throw new AssertionError("missing identity must fail closed");
    }
}
