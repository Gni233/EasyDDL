#!/usr/bin/env bash
# Deterministic, SDK-free regression of the helper used by NotificationCapture.
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
cat > "$work/RetainedNotificationRetryTest.java" <<'JAVA'
package app.easyddl.android;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;

public final class RetainedNotificationRetryTest {
    private static final String QQ = "QQ", WX = "WeChat";

    private static void eq(Object actual, Object expected) {
        if (!actual.equals(expected)) throw new AssertionError("expected " + expected + ", got " + actual);
    }

    public static void main(String[] args) {
        var queue = new ArrayDeque<Runnable>();
        var deliveries = new ArrayList<Map<String, String>>();
        var retry = new RetainedNotificationRetry<String>(queue::add, (connection, scopes) -> deliveries.add(scopes));
        long first = retry.connection();

        retry.update(first, List.of(QQ), Map.of(QQ, "qq-before"));
        retry.update(first, List.of(QQ), Map.of(QQ, "qq-current"));
        retry.update(first, List.of(WX), Map.of(WX, "wx"));
        eq(queue.size(), 1);
        queue.remove().run();
        eq(deliveries, List.of(Map.of(QQ, "qq-current", WX, "wx")));
        eq(queue.size(), 0);

        retry.update(first, List.of(QQ, WX), Map.of(QQ, "qq-current", WX, "wx"));
        retry.update(first, List.of(QQ), Map.of()); // A later check found content or no longer selects QQ.
        eq(queue.size(), 1);
        queue.remove().run();
        eq(deliveries.get(1), Map.of(WX, "wx"));

        retry.update(first, List.of(QQ), Map.of(QQ, "disabled-before-timer"));
        retry.update(first, List.of(QQ), Map.of());
        queue.remove().run();
        eq(deliveries.size(), 2);

        retry.update(first, List.of(QQ), Map.of(QQ, "prior-binding"));
        retry.reset(); // Same service instance can disconnect and bind again.
        long second = retry.connection();
        eq(retry.current(first), false);
        retry.update(first, List.of(QQ), Map.of(QQ, "late-prior-result"));
        eq(queue.size(), 1);
        retry.update(second, List.of(WX), Map.of(WX, "new-binding"));
        eq(queue.size(), 2);
        queue.remove().run(); // Stale timer must not clear the new connection's scheduled retry.
        eq(deliveries.size(), 2);
        retry.update(second, List.of(QQ), Map.of(QQ, "new-qq"));
        eq(queue.size(), 1);
        queue.remove().run();
        eq(deliveries.get(2), Map.of(WX, "new-binding", QQ, "new-qq"));

        var rejectNext = new boolean[] { true };
        var failures = new RetainedNotificationRetry<String>(work -> {
            if (rejectNext[0]) throw new RejectedExecutionException("listener shutting down");
            queue.add(work);
        }, (connection, scopes) -> deliveries.add(scopes));
        failures.update(failures.connection(), List.of(QQ), Map.of(QQ, "rejected"));
        eq(queue.size(), 0);
        rejectNext[0] = false;
        failures.update(failures.connection(), List.of(WX), Map.of(WX, "available-again"));
        queue.remove().run();
        eq(deliveries.get(3), Map.of(WX, "available-again"));

        System.out.println("Retained notification retry host regression passed");
    }
}
JAVA
compiler=(javac)
if ! command -v javac >/dev/null 2>&1; then
    compiler=(java -m jdk.compiler/com.sun.tools.javac.Main)
fi
"${compiler[@]}" -source 17 -target 17 -d "$work/classes" \
    "$root/app/src/main/java/app/easyddl/android/RetainedNotificationRetry.java" \
    "$work/RetainedNotificationRetryTest.java"
java -ea -cp "$work/classes" app.easyddl.android.RetainedNotificationRetryTest
