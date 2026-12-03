using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Threading.Tasks;

internal sealed class WindowsSubmission
{
    private readonly Stopwatch elapsed = Stopwatch.StartNew();
    internal readonly string Id, SummarySlot, SummaryId;
    internal readonly long SentAt = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
    internal readonly Dictionary<string, string> Versions;
    internal readonly TaskCompletionSource<bool> Resolved = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
    internal ulong Navigation;
    internal bool EvidenceSent;

    internal WindowsSubmission(string id, Dictionary<string, string> versions, string summarySlot, string summaryId)
    {
        Id = id;
        Versions = versions;
        SummarySlot = summarySlot;
        SummaryId = summaryId;
    }

    internal bool Departing { get { return elapsed.ElapsedMilliseconds < 7000; } }
    internal bool AwaitingResult { get { return elapsed.ElapsedMilliseconds < 20000; } }
}
