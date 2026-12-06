package app.easyddl.android;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.os.Build;

public final class GitHubSyncJob extends JobService {
    static final int ID = 7224;
    private JobParameters running;
    private AndroidSync device;

    static boolean reconcile(Context context, boolean enabled) {
        var scheduler = context.getSystemService(JobScheduler.class);
        var existing = scheduler.getPendingJob(ID);
        if (!enabled) {
            if (existing != null) scheduler.cancel(ID);
            return true;
        }
        if (existing != null) return true;
        var job = new JobInfo.Builder(ID, new ComponentName(context, GitHubSyncJob.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true)
                .setPeriodic(15 * 60_000L).build();
        return scheduler.schedule(job) == JobScheduler.RESULT_SUCCESS;
    }

    @Override public boolean onStartJob(JobParameters parameters) {
        if (running != null) return false;
        device = AndroidSync.get(this);
        if (device == null) {
            reconcile(this, false);
            return false;
        }
        var network = Build.VERSION.SDK_INT >= 28 ? parameters.getNetwork() : null;
        if (Build.VERSION.SDK_INT >= 28 && network == null) return false;
        if (!device.syncScheduled(network, () -> finish(parameters))) return false;
        running = parameters;
        return true;
    }

    private void finish(JobParameters parameters) {
        if (running != parameters) return;
        running = null;
        jobFinished(parameters, false);
    }

    @Override public boolean onStopJob(JobParameters parameters) {
        if (running != parameters) return false;
        running = null;
        return device.stopScheduled();
    }

    @Override public void onDestroy() {
        if (running != null) device.stopScheduled();
        running = null;
        super.onDestroy();
    }
}
