#!/usr/bin/env bash
# SDK-free host regression of the production Android JobService scheduling boundary.
# Doubles model only the API calls consumed by GitHubSyncJob, not Android itself.
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
source="${1:-$root/app/src/main/java/app/easyddl/android/GitHubSyncJob.java}"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
cd "$work"
mkdir -p android/{app/job,content,net,os,util} app/easyddl/android
cat >android/content/Context.java <<'JAVA'
package android.content;
public class Context {
    public Object service;
    public <T> T getSystemService(Class<T> type) { return type.cast(service); }
}
JAVA
cat >android/content/ComponentName.java <<'JAVA'
package android.content;
public record ComponentName(Context context, Class<?> service) {}
JAVA
cat >android/net/Network.java <<'JAVA'
package android.net;
public class Network {}
JAVA
cat >android/os/Build.java <<'JAVA'
package android.os;
public class Build { public static class VERSION { public static int SDK_INT = 28; } }
JAVA
cat >android/util/Log.java <<'JAVA'
package android.util;
public class Log { public static int w(String tag, String message) { return 0; } }
JAVA
cat >android/app/job/JobParameters.java <<'JAVA'
package android.app.job;
import android.net.Network;
public record JobParameters(Network getNetwork) {}
JAVA
cat >android/app/job/JobService.java <<'JAVA'
package android.app.job;
import android.content.Context;
public abstract class JobService extends Context {
    public abstract boolean onStartJob(JobParameters args);
    public abstract boolean onStopJob(JobParameters args);
    public void onDestroy() {}
    public int finished;
    public JobParameters last;
    public void jobFinished(JobParameters args, boolean retry) {
        if (retry) throw new AssertionError("Unexpected retry on successful finish");
        this.last = args;
        finished++;
    }
}
JAVA
cat >android/app/job/JobInfo.java <<'JAVA'
package android.app.job;
import android.content.ComponentName;
public record JobInfo(int id, ComponentName component, int network, boolean persisted, long periodic) {
    public static final int NETWORK_TYPE_ANY = 1;
    public static class Builder {
        final int id;
        final ComponentName component;
        int network;
        boolean persisted;
        long periodic;
        public Builder(int id, ComponentName component) { this.id = id; this.component = component; }
        public Builder setRequiredNetworkType(int value) { network = value; return this; }
        public Builder setPersisted(boolean value) { persisted = value; return this; }
        public Builder setPeriodic(long value) { periodic = value; return this; }
        public JobInfo build() { return new JobInfo(id, component, network, persisted, periodic); }
    }
}
JAVA
cat >android/app/job/JobScheduler.java <<'JAVA'
package android.app.job;
public class JobScheduler {
    public static final int RESULT_SUCCESS = 1;
    public static final int RESULT_FAILURE = 0;
    public String throwsOn = "";
    public JobInfo current;
    public int schedules;
    public int cancellations;
    public int returnCode = RESULT_SUCCESS;
    private void mayFail(String op) {
        if (throwsOn.equals(op)) throw new IllegalStateException("Simulated system rejection");
    }
    public JobInfo getPendingJob(int id) {
        if (id != 7224) throw new AssertionError("Job ID changed");
        mayFail("get");
        return current;
    }
    public int schedule(JobInfo job) {
        mayFail("schedule");
        schedules++;
        if (returnCode == RESULT_SUCCESS) current = job;
        return returnCode;
    }
    public void cancel(int id) {
        if (id != 7224) throw new AssertionError("Job ID changed");
        mayFail("cancel");
        cancellations++;
        current = null;
    }
}
JAVA
cat >app/easyddl/android/AndroidSync.java <<'JAVA'
package app.easyddl.android;
import android.content.Context;
import android.net.Network;
class AndroidSync {
    static AndroidSync device;
    static AndroidSync get(Context context) { return device; }
    Runnable done;
    Network bound;
    boolean stopped;
    boolean syncScheduled(Network network, Runnable callback) {
        bound = network;
        done = callback;
        return true;
    }
    boolean stopScheduled() { stopped = true; return true; }
}
JAVA
cat >app/easyddl/android/GitHubSyncJobHostTest.java <<'JAVA'
package app.easyddl.android;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.content.Context;
import android.net.Network;
public class GitHubSyncJobHostTest {
    static void check(boolean okay, String why) {
        if (!okay) throw new AssertionError(why);
    }
    public static void main(String[] args) {
        var ctx = new Context();
        check(!GitHubSyncJob.reconcile(ctx, true), "missing service is not a successful schedule");
        check(!GitHubSyncJob.reconcile(ctx, false), "missing service cannot verify cancellation");

        var scheduler = new JobScheduler();
        ctx.service = scheduler;
        scheduler.throwsOn = "get";
        check(!GitHubSyncJob.reconcile(ctx, true), "Binder lookup failure does not escape");
        scheduler.throwsOn = "schedule";
        check(!GitHubSyncJob.reconcile(ctx, true), "scheduling exception does not escape");
        scheduler.throwsOn = "";
        scheduler.returnCode = JobScheduler.RESULT_FAILURE;
        check(!GitHubSyncJob.reconcile(ctx, true), "registration rejection reaches caller");
        scheduler.returnCode = JobScheduler.RESULT_SUCCESS;
        check(GitHubSyncJob.reconcile(ctx, true), "transient scheduler failure allows a later retry");
        var job = scheduler.current;
        check(job.id() == 7224 && job.component().service() == GitHubSyncJob.class
                && job.network() == JobInfo.NETWORK_TYPE_ANY && job.persisted() && job.periodic() == 900000L,
                "existing service, ID, network, persistence and schedule are retained");
        int schedules = scheduler.schedules;
        check(GitHubSyncJob.reconcile(ctx, true) && scheduler.schedules == schedules,
                "already-pending job is not replaced");
        scheduler.throwsOn = "cancel";
        check(!GitHubSyncJob.reconcile(ctx, false) && scheduler.current == job,
                "cancellation rejection does not escape or claim disabled state");
        scheduler.throwsOn = "";
        check(GitHubSyncJob.reconcile(ctx, false) && scheduler.current == null && scheduler.cancellations == 1,
                "existing job is cancelled when disabled");

        var service = new GitHubSyncJob();
        service.service = scheduler;
        AndroidSync.device = new AndroidSync();
        var network = new Network();
        var first = new JobParameters(network);
        var second = new JobParameters(network);
        check(!service.onStartJob(new JobParameters(null)), "API 28+ requires the assigned network");
        check(service.onStartJob(first) && AndroidSync.device.bound == network, "runs on the assigned network");
        var stale = AndroidSync.device.done;
        check(!service.onStartJob(second), "running job rejects duplicate start");
        check(service.onStopJob(first) && AndroidSync.device.stopped, "stop cancels old work");
        check(service.onStartJob(second), "scheduler can restart after stop");
        stale.run();
        check(service.finished == 0, "stale completion does not finish the new run");
        AndroidSync.device.done.run();
        check(service.finished == 1 && service.last == second, "current completion finishes once");
        System.out.println("GitHubSyncJob host regression passed");
    }
}
JAVA
# Some headless JDK images expose the compiler module without a javac launcher.
compiler=(javac)
if ! command -v javac >/dev/null 2>&1; then
    compiler=(java -m jdk.compiler/com.sun.tools.javac.Main)
fi
mapfile -t fixtures < <(find android app -name '*.java' | sort)
"${compiler[@]}" -source 17 -target 17 -d classes "$source" "${fixtures[@]}"
java -ea -cp classes app.easyddl.android.GitHubSyncJobHostTest
