package app.easyddl.android;

import android.content.Context;
import android.util.Log;

import app.easyddl.core.CourseChecks;
import app.easyddl.core.CourseLinks;
import app.easyddl.core.CourseLinks.Provider;
import app.easyddl.core.CourseReview;
import app.easyddl.core.Intake;
import app.easyddl.core.PendingCourseReceipts;

import java.io.IOException;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/** Keeps a check tied to the tracked assignment that the user opened. */
final class CourseReturnReviews {
    record Work(PendingCourseReceipts.Request request, Provider provider, String address) {}

    private CourseReturnReviews() {}

    static synchronized boolean remember(Context context, long id, String original, String visited) {
        return remember(context, id, original, visited, false, 0);
    }

    static synchronized void ensurePending(Context context, long id, String original) {
        remember(context, id, original, original, true, 0);
    }

    static synchronized boolean rememberSubmission(Context context, long id, String original, String visited, long sentAt) {
        return sentAt > 0 && remember(context, id, original, visited, false, sentAt);
    }

    private static boolean remember(Context context, long id, String original, String visited, boolean onlyIfMissing, long sentAt) {
        long now = System.currentTimeMillis();
        var provider = CourseSync.provider(original);
        if (provider == null || !provider.accepts(visited) || sentAt > now) return false;
        String key = CourseLinks.assignmentKey(original);
        String actual = CourseLinks.assignmentKey(visited);
        if (CourseLinks.assignmentMatch(key, actual) != 2 && !CourseLinks.issuedAnswerOf(key, actual)) return false;
        try (var inbox = new InboxStore(context)) {
            var item = id > 0 ? inbox.find(id) : inbox.exactAssignment(original);
            if (!eligible(item, provider, now) || CourseLinks.assignmentMatch(key, CourseLinks.assignmentKey(item.link())) != 2) return false;
            var queue = queue(context);
            if (onlyIfMissing && (item.submitted() || queue.ordered().stream()
                    .anyMatch(request -> CourseLinks.assignmentMatch(key, request.key()) > 0))) return false;
            var ref = inbox.itemRef(item.id());
            if (ref == null) return false;
            if (sentAt > 0) queue.addSubmission(ref, actual, sentAt);
            else queue.add(ref, key, now, true);
        } catch (IOException | RuntimeException unavailable) {
            Log.w("EasyDdl", "Could not remember course receipt review", unavailable);
            return false;
        }
        new CourseSync(context).assignmentReached(provider);
        CourseSyncJob.schedule(context);
        return true;
    }

    static synchronized List<Work> pending(Context context, long now) {
        var queue = queue(context);
        var requests = queue.ordered();
        if (requests.isEmpty()) return List.of();
        var pending = new ArrayList<Work>();
        try (var inbox = new InboxStore(context)) {
            for (var request : requests) {
                var work = resolve(inbox, request, now);
                if (work == null || settled(context, inbox, work, request.work().at(), now, true)) queue.finish(request, true, now);
                else pending.add(work);
            }
        } catch (IOException | RuntimeException unavailable) {
            Log.w("EasyDdl", "Could not read course receipt reviews", unavailable);
        }
        return List.copyOf(pending);
    }

    static synchronized boolean current(Context context, Work work, long now) {
        if (!queue(context).current(work.request())) return false;
        try (var inbox = new InboxStore(context)) {
            return work.equals(resolve(inbox, work.request(), now));
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    static synchronized void finish(Context context, Work work, boolean verified, long started, long now) {
        try (var inbox = new InboxStore(context)) {
            queue(context).finish(work.request(), verified && settled(context, inbox, work, started, now, false), now);
        } catch (IOException | RuntimeException unavailable) {
            Log.w("EasyDdl", "Could not finish course receipt review", unavailable);
        }
    }

    static synchronized boolean saveSubmissionReceipt(Context context, Work work, CourseChecks.Receipt receipt) {
        var request = work.request();
        var queue = queue(context);
        if (!request.submittedOnly() || !request.accepts(receipt) || !queue.current(request)) return false;
        try (var inbox = new InboxStore(context)) {
            long now = System.currentTimeMillis();
            if (!work.equals(resolve(inbox, request, now))) return false;
            var item = inbox.rememberedEntry(request.work().ref());
            if (item == null || !inbox.saveAssignmentReceipt(work.provider(), request.key(), receipt, item.id())) return false;
            queue.finish(request, true, now);
            return true;
        } catch (IOException | RuntimeException unavailable) {
            Log.w("EasyDdl", "Could not save a resumed course receipt", unavailable);
            return false;
        }
    }

    private static Work resolve(InboxStore inbox, PendingCourseReceipts.Request request, long now) {
        var item = inbox.rememberedEntry(request.work().ref());
        var provider = item == null ? null : CourseSync.provider(item.link());
        if (provider == null || request.expired(now) || request.work().at() < CourseReview.cutoff(now, ZoneId.systemDefault())
                || !eligible(item, provider, now)) return null;
        String key = CourseLinks.assignmentKey(item.link());
        if (CourseLinks.assignmentMatch(request.key(), key) != 2 && !CourseLinks.issuedAnswerOf(request.key(), key)
                && !(request.submittedOnly() && CourseLinks.issuedAnswerOf(key, request.key()))) return null;
        return new Work(request, provider, item.link());
    }

    private static boolean eligible(InboxStore.Entry item, Provider provider, long now) {
        return item != null && item.kind() == Intake.Kind.HOMEWORK && !item.demo() && !item.general().status().sourceClosed()
                && CourseReview.exactClass(CourseReview.target(provider, item.link(), item.updated(), item.due(),
                        CourseReview.cutoff(now, ZoneId.systemDefault())));
    }

    private static boolean settled(Context context, InboxStore inbox, Work work, long since, long now, boolean submittedOnly) {
        var request = work.request();
        var item = inbox.rememberedEntry(request.work().ref());
        if (item == null) return false;
        var directory = context.getFilesDir().toPath();
        var zone = ZoneId.systemDefault();
        var prior = request.submittedOnly() ? CourseChecks.exactReceipt(directory, work.provider(), request.key(), now, zone)
                : CourseChecks.detail(directory, work.provider(), work.address(), now, zone, null).receipt();
        return request.accepts(prior) && prior.checkedAt() >= since && (!submittedOnly || prior.status() == CourseChecks.Status.SUBMITTED)
                && (prior.status() != CourseChecks.Status.SUBMITTED || item.submitted())
                && (!prior.reopens() || !item.submitted());
    }

    private static PendingCourseReceipts queue(Context context) {
        return new PendingCourseReceipts(context.getFilesDir().toPath());
    }
}
