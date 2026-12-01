using System;
using System.Threading.Tasks;

internal sealed class CourseNavigationState
{
    internal sealed class Load
    {
        internal readonly TaskCompletionSource<bool> Completion = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
        internal ulong? Id;
        internal string Expected;

        internal Load(string destination) { Expected = destination; }
    }

    private ulong? current;
    private bool ready;
    private bool abandoned;
    private string replacement;
    private Load pending;
    private bool AwaitingStart { get { return pending != null && !pending.Id.HasValue && !pending.Completion.Task.IsCompleted; } }
    internal bool HasReadyDocument { get { return ready; } }

    internal bool CanReuse(string source, string destination)
    {
        return ready && SameAddress(source, destination);
    }

    internal Load Plan(string destination)
    {
        if (pending != null) pending.Completion.TrySetResult(false);
        ready = false;
        replacement = null;
        pending = new Load(destination);
        return pending;
    }

    internal bool Starting(ulong id, string address, bool redirected)
    {
        if (redirected) return current == id && !abandoned && replacement == null && !AwaitingStart;
        current = id;
        ready = false;
        abandoned = false;
        replacement = null;
        if (pending == null || pending.Completion.Task.IsCompleted) return true;
        if (pending.Expected != null && SameAddress(address, pending.Expected))
        {
            pending.Id = id;
            pending.Expected = null;
        }
        else pending.Completion.TrySetResult(false);
        return true;
    }

    internal void Replace(ulong id, string destination)
    {
        if (current != id || abandoned) return;
        replacement = destination;
        if (pending != null && pending.Id == id && !pending.Completion.Task.IsCompleted) pending.Expected = destination;
    }

    internal bool CanReplace(ulong id, string destination)
    {
        return current == id && !abandoned && replacement == destination;
    }

    internal void Reject(ulong id)
    {
        if (current != id) return;
        abandoned = true;
        ready = false;
        replacement = null;
        if (pending != null && pending.Id == id) pending.Completion.TrySetResult(false);
    }

    internal bool Completed(ulong id, bool succeeded, bool canceled)
    {
        if (current != id || abandoned || AwaitingStart || replacement != null) return false;
        ready = succeeded;
        replacement = null;
        if (pending != null && pending.Id == id) pending.Completion.TrySetResult(succeeded);
        return !canceled;
    }

    internal bool IsReady(Load load)
    {
        return pending == load && load.Id.HasValue && current == load.Id && ready;
    }

    internal void Release(Load load, bool timedOut)
    {
        if (pending != load) return;
        if ((timedOut || !load.Completion.Task.IsCompleted) && (!load.Id.HasValue || current == load.Id))
        {
            abandoned = true;
            ready = false;
            replacement = null;
            load.Completion.TrySetResult(false);
        }
        pending = null;
    }

    private static bool SameAddress(string left, string right)
    {
        Uri first, second;
        return Uri.TryCreate(left, UriKind.Absolute, out first) && Uri.TryCreate(right, UriKind.Absolute, out second)
            && string.Equals(first.AbsoluteUri, second.AbsoluteUri, StringComparison.Ordinal);
    }
}
