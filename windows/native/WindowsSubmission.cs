using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Threading.Tasks;

internal sealed class WindowsSubmission
{
    private readonly Stopwatch elapsed = Stopwatch.StartNew();
    internal readonly string Id, SummarySlot, SummaryId;
    internal readonly string Document;
    internal readonly Dictionary<string, object> PriorStatus;
    internal readonly long SentAt = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
    internal readonly Dictionary<string, string> Versions;
    internal readonly TaskCompletionSource<bool> Recorded = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
    internal readonly TaskCompletionSource<bool> Resolved = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
    internal ulong Navigation;
    internal bool EvidenceSent;
    internal TaskCompletionSource<bool> ContinueList;

    internal WindowsSubmission(string id, Dictionary<string, string> versions, string summarySlot, string summaryId,
        string document, Dictionary<string, object> priorStatus)
    {
        Id = id;
        Versions = versions;
        SummarySlot = summarySlot;
        SummaryId = summaryId;
        Document = document;
        PriorStatus = priorStatus;
    }

    internal bool Departing { get { return elapsed.ElapsedMilliseconds < 7000; } }
    internal bool AwaitingResult { get { return elapsed.ElapsedMilliseconds < 20000; } }
    internal int Remaining { get { return (int)Math.Max(0, 20000 - elapsed.ElapsedMilliseconds); } }
}
