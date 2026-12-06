package app.easyddl.core;

import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;

public final class ApprovalReceiptsCases {
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final String APP = AgendaSource.applicationKey("fixture.feishu");
    private static final String OTHER_APP = AgendaSource.applicationKey("fixture.other");
    private static final String HOST = "https://applink.feishu.cn/client/mini_program/open?";
    private static final String FEISHU = "appId=cli_9cb844403dbb9108";
    private static final String LARK = "appId=cli_9c7cc8a9a9edd105";
    private static final String DETAIL = "&path=pages%2Fdetail%2Findex%3FinstanceId%3D";
    private static final String ID = "7418929504369377284";
    private static final String MOBILE = HOST + FEISHU + DETAIL + ID;
    private static final String DESKTOP = HOST + "mode=appCenter&" + FEISHU + "&width=1136&height=750"
            + "&path=pc%2Fpages%2Fin-process%2Findex%3FinstanceId%3D" + ID;
    private static final String LARK_LINK = HOST + LARK + DETAIL + ID;
    private static final String OTHER_ACTION = HOST + FEISHU + DETAIL + "7418929504369377285";
    private static final String CLOCK = "2026-12-02T00:10:00+08:00";
    private static final long COMPLETED = OffsetDateTime.parse(CLOCK).toInstant().toEpochMilli();
    private static final long SENT = COMPLETED + 2_000;

    public static void main(String[] args) {
        identities();
        notices();
        matches();
        lateOriginals();
        splitOriginals();
        System.out.println("PASS documented approval detail identity and precise same-application terminal evidence");
    }

    private static void identities() {
        String instance = ApprovalReceipts.identityForLink(MOBILE);
        require(instance != null && instance.equals(ApprovalReceipts.identityForLink(DESKTOP))
                && instance.equals(ApprovalReceipts.identityForLink(MOBILE + "&mode=sidebar-semi"))
                && !instance.equals(ApprovalReceipts.identityForLink(LARK_LINK)), "official desktop/mobile equivalence and brand separation");
        String code = "81D31358-93AF-92D6-7425-01A5D67C4E71";
        require(ApprovalReceipts.identityForLink(HOST + FEISHU + DETAIL + code)
                .equals(ApprovalReceipts.identityForLink(HOST + FEISHU + DETAIL + code.toLowerCase(java.util.Locale.ROOT))),
                "canonical UUID code");
        for (String invalid : List.of("http:" + MOBILE.substring(6), MOBILE.replace("applink.feishu.cn", "applink.feishu.cn.example"),
                MOBILE.replace("applink.feishu.cn", "untrusted@applink.feishu.cn"), MOBILE.replace("applink.feishu.cn", "applink.feishu.cn:444"),
                MOBILE + "#" + ID, MOBILE + "&" + FEISHU, MOBILE + DETAIL + ID, MOBILE + "%26instanceId%3D123",
                MOBILE.replace("mini_program/open", "mini_program/start"), MOBILE.replace("%3F", "%253F"),
                MOBILE.replace("cli_9cb844403dbb9108", "cli_editor"), MOBILE.replace("detail", "approval-list"),
                MOBILE.replace(ID, "%ZZ"), MOBILE + "&redirect=https://example.org")) {
            require(ApprovalReceipts.identityForLink(invalid) == null, "only a precise official detail route can identify an instance");
        }
    }

    private static void notices() {
        String approved = terminal(MOBILE, CLOCK);
        require(ApprovalReceipts.approved(approved, SENT, SHANGHAI).completedAt() == COMPLETED
                && ApprovalReceipts.approved(terminal(MOBILE, "2026-12-02 00:10"), SENT, SHANGHAI).completedAt() == COMPLETED
                && ApprovalReceipts.approved(terminal(MOBILE, Long.toString(COMPLETED)), SENT, SHANGHAI).completedAt() == COMPLETED,
                "explicit offset, unambiguous local clock and provider epoch give the business time");
        require(ApprovalReceipts.approved(terminal(LARK_LINK, CLOCK).replace("飞书审批通知", "Lark 审批通知"), SENT, SHANGHAI) != null,
                "documented Lark variant stays distinguishable");
        require(ApprovalReceipts.approved(terminal(MOBILE, "2026-11-01 01:30"), SENT, ZoneId.of("America/New_York")) == null,
                "ambiguous local time cannot establish ordering");
        for (String invalid : List.of(pending(MOBILE), approved.replace("APPROVED", "未通过"),
                approved.replace("APPROVED", "已通过，仍需你处理"), approved.replace("审批实例状态", "审批节点状态"),
                "同事转发\n" + approved, approved + "\n原消息：飞书审批", approved.replace("设备采购", "同事转发的审批"),
                approved + "\n审批实例状态：PENDING", approved + "\n审批详情：" + MOBILE, terminal(LARK_LINK, CLOCK),
                terminal(MOBILE, "昨天 00:10"), terminal(MOBILE, "2026-02-31 00:10"), terminal(MOBILE, "2026-12-02 00:11"),
                approved.replace("审批完成时间：" + CLOCK + "\n", ""))) {
            require(ApprovalReceipts.approved(invalid, SENT, SHANGHAI) == null, "no authority from paraphrases, forwards or uncertain clock");
        }
    }

    private static void matches() {
        var approval = ApprovalReceipts.approved(terminal(DESKTOP, CLOCK), SENT, SHANGHAI);
        var pending = original(201, APP, pending(MOBILE), COMPLETED - 6_000);
        var otherApp = original(301, OTHER_APP, pending(MOBILE), COMPLETED - 3_000);
        var otherAction = original(202, APP, pending(OTHER_ACTION), COMPLETED - 4_000);
        require(new ApprovalReceipts.Match(201, COMPLETED, true).equals(
                ApprovalReceipts.match(APP, approval, List.of(otherApp, otherAction, pending), SHANGHAI)),
                "same subject or different app never supersedes exact known identity");
        require(ApprovalReceipts.match(APP, approval, List.of(otherApp, otherAction), SHANGHAI) == null
                && ApprovalReceipts.match(APP, approval, List.of(original(201, APP, "转发\n" + pending(MOBILE), COMPLETED - 8_000)), SHANGHAI) == null
                && ApprovalReceipts.match(APP, approval, List.of(pending, original(203, APP, pending(MOBILE), COMPLETED - 6_000)), SHANGHAI) == null
                && ApprovalReceipts.match(APP, approval, List.of(pending,
                        original(203, APP, "设备审批\n" + MOBILE, COMPLETED - 7_000)), SHANGHAI) == null
                && ApprovalReceipts.match(APP, approval, List.of(pending, original(201, APP, pending(OTHER_ACTION), COMPLETED - 6_000)), SHANGHAI) == null,
                "unrelated, forwarded, ambiguous, or conflicting pending originals cannot close");
        require(ApprovalReceipts.match(APP, approval, List.of(pending,
                        original(201, APP, terminal(MOBILE, "昨天 00:10"), COMPLETED - 7_000)), SHANGHAI).settle(),
                "a record without a valid completion clock cannot consume a formal receipt");
        require(ItemActions.label(Intake.Kind.OTHER, MOBILE).equals("查看审批")
                        && ItemActions.label(Intake.Kind.OTHER, "https://example.org/approval").equals("打开原链接"),
                "the item exposes its official approval entry and leaves general links alone");
        var alreadyRecorded = original(201, APP, terminal(MOBILE, CLOCK), SENT);
        var delayed = original(201, APP, pending(MOBILE), COMPLETED);
        var contradictory = original(201, APP, pending(MOBILE).replace("PENDING", "REJECTED"), COMPLETED + 1_000);
        var nextDay = ApprovalReceipts.approved(terminal(MOBILE, CLOCK), SENT + 86_400_000L, SHANGHAI);
        var later = ApprovalReceipts.approved(terminal(MOBILE, "2026-12-02T01:10:00+08:00"), SENT + 7_200_000, SHANGHAI);
        var stale = new ApprovalReceipts.Match(201, COMPLETED, false);
        require(stale.equals(ApprovalReceipts.match(APP, nextDay, List.of(pending, alreadyRecorded), SHANGHAI))
                && stale.equals(ApprovalReceipts.match(APP, approval, List.of(pending, delayed), SHANGHAI))
                && stale.equals(ApprovalReceipts.match(APP, approval, List.of(pending, contradictory), SHANGHAI))
                && !ApprovalReceipts.match(APP, later, List.of(pending, alreadyRecorded), SHANGHAI).settle(),
                "stale, duplicate or second terminal evidence remain quiet on the known item");
        String localReceipt = terminal(MOBILE, "2026-12-02 00:10");
        var utc = ZoneId.of("UTC");
        var movedReplay = ApprovalReceipts.approved(localReceipt, SENT + 86_400_000L, utc);
        require(movedReplay.completedAt() > SENT && !ApprovalReceipts.match(APP, movedReplay,
                List.of(pending, original(201, APP, localReceipt, SENT)), utc).settle(), "time zone changes never revive a consumed receipt");
    }

    private static String pending(String link) {
        return "飞书审批通知\n审批事项：设备采购\n审批实例状态：PENDING\n审批详情：" + link;
    }

    private static void lateOriginals() {
        String originalBody = pending(MOBILE);
        long originalTime = COMPLETED - 10_000;
        var receipt = original(401, APP, terminal(DESKTOP, CLOCK), SENT);
        var sameReceipt = original(401, APP, terminal(MOBILE, Long.toString(COMPLETED)), SENT + 1000);
        var olderOpen = original(401, APP, pending(MOBILE), originalTime + 1000);
        var unrelated = original(402, APP, terminal(OTHER_ACTION, CLOCK), SENT);
        var otherApp = original(403, OTHER_APP, terminal(DESKTOP, CLOCK), SENT);
        var lark = original(404, APP, terminal(LARK_LINK, CLOCK).replace("飞书审批通知", "Lark 审批通知"), SENT);
        var expected = new ApprovalReceipts.Match(401, COMPLETED, true);
        require(ApprovalReceipts.pending(originalBody, SHANGHAI) && !ApprovalReceipts.pending(receipt.body(), SHANGHAI)
                && !ApprovalReceipts.pending("转发\n" + originalBody, SHANGHAI), "only a strict pending envelope starts late matching");
        require(expected.equals(ApprovalReceipts.recover(APP, originalBody, originalTime,
                List.of(receipt), Set.of(), SHANGHAI)), "a late mobile original adopts the stored desktop receipt item");
        require(expected.equals(ApprovalReceipts.recover(APP, originalBody, originalTime,
                List.of(otherApp, sameReceipt, unrelated, olderOpen, lark, receipt), Set.of(), SHANGHAI)),
                "duplicate equivalent receipts are harmless, older opens associate once, other brands and apps remain independent");
        require(ApprovalReceipts.recover(APP, originalBody, originalTime, List.of(receipt), Set.of(401L), SHANGHAI) == null
                && ApprovalReceipts.recover(APP, originalBody, COMPLETED, List.of(receipt), Set.of(), SHANGHAI) == null
                && ApprovalReceipts.recover(APP, originalBody, originalTime, List.of(otherApp, lark), Set.of(), SHANGHAI) == null
                && ApprovalReceipts.recover(APP, "转发\n" + originalBody, originalTime, List.of(receipt), Set.of(), SHANGHAI) == null,
                "processed history, equal business time, another source and a forwarded original cannot close");
        for (var conflict : List.of(
                original(405, APP, pending(MOBILE), originalTime),
                original(405, APP, terminal(MOBILE, CLOCK), SENT),
                original(401, APP, pending(OTHER_ACTION), originalTime),
                original(401, APP, pending(MOBILE), COMPLETED + 1000),
                original(401, APP, "普通审批结果\n审批详情：" + MOBILE, originalTime),
                original(401, APP, pending(MOBILE).replace("PENDING", "REJECTED"), originalTime),
                original(401, APP, terminal(MOBILE, "2026-12-02T00:09:59+08:00"), SENT),
                original(401, APP, terminal(MOBILE, CLOCK), COMPLETED - 1))) {
            require(ApprovalReceipts.recover(APP, originalBody, originalTime, List.of(receipt, conflict), Set.of(), SHANGHAI) == null,
                    "multiple rows, competing instance, unstructured state, conflicting completion or impossible time reject recovery");
        }
    }

    private static String terminal(String link, String time) {
        return "飞书审批通知\n审批事项：设备采购\n审批实例状态：APPROVED\n审批完成时间：" + time + "\n审批详情：" + link;
    }

    private static void splitOriginals() {
        String identity = ApprovalReceipts.identityForNotice(pending(MOBILE), SHANGHAI);
        require(identity != null && identity.equals(ApprovalReceipts.identityForNotice(terminal(DESKTOP, CLOCK), SHANGHAI))
                && ApprovalReceipts.identityForNotice(terminal(MOBILE, "昨天 00:10"), SHANGHAI) == null
                && ApprovalReceipts.identityForNotice("转发\n" + pending(MOBILE), SHANGHAI) == null,
                "probe exact complete envelopes without consulting history");
        var open = original(501, APP, pending(MOBILE), COMPLETED - 6_000);
        var openAgain = original(501, APP, pending(DESKTOP), COMPLETED - 5_000);
        var receipt = original(502, APP, terminal(DESKTOP, CLOCK), SENT);
        var receiptAgain = original(502, APP, terminal(MOBILE, Long.toString(COMPLETED)), SENT + 1_000);
        var unrelated = original(503, APP, pending(OTHER_ACTION), COMPLETED - 2_000);
        var otherApp = original(504, OTHER_APP, terminal(MOBILE, CLOCK), SENT);
        var expected = new ApprovalReceipts.Split(501, 502, COMPLETED);
        require(expected.equals(ApprovalReceipts.split(APP, identity,
                List.of(receiptAgain, otherApp, openAgain, unrelated, receipt, open), Set.of(), SHANGHAI)),
                "the exact roles survive input order, harmless duplicates and unrelated app rows");
        require(ApprovalReceipts.split(APP, identity, List.of(receipt, open), Set.of(501L), SHANGHAI) == null
                && ApprovalReceipts.split(APP, identity, List.of(receipt, open), Set.of(502L), SHANGHAI) == null
                && ApprovalReceipts.split(APP, identity, List.of(open, otherApp), Set.of(), SHANGHAI) == null
                && ApprovalReceipts.split(APP, identity, List.of(open, openAgain), Set.of(), SHANGHAI) == null,
                "both items must be unprotected and from the same app");
        for (var conflict : List.of(
                original(505, APP, pending(MOBILE), COMPLETED - 4_000),
                original(505, APP, terminal(MOBILE, CLOCK), SENT),
                original(505, APP, "普通审批\n审批详情：" + MOBILE, COMPLETED - 4_000),
                original(501, APP, pending(OTHER_ACTION), COMPLETED - 4_000),
                original(502, APP, pending(MOBILE), COMPLETED - 4_000),
                original(501, APP, terminal(MOBILE, CLOCK), SENT),
                original(501, APP, pending(MOBILE), COMPLETED),
                original(501, APP, "普通审批通知", COMPLETED - 4_000),
                original(502, APP, "普通审批\n审批详情：" + MOBILE, COMPLETED - 4_000),
                original(502, APP, terminal(MOBILE, "2026-12-02T00:10:01+08:00"), SENT),
                original(502, APP, terminal(MOBILE, CLOCK), COMPLETED - 1))) {
            require(ApprovalReceipts.split(APP, identity, List.of(open, receipt, conflict), Set.of(), SHANGHAI) == null,
                    "extra candidate, role changes, competing or loose evidence, stale pending or inconsistent terminal blocks a split proof");
        }
        require(ApprovalReceipts.split(APP, identity,
                List.of(open, original(502, APP, terminal(MOBILE, "2026-12-02T00:09:10+08:00"), SENT)), Set.of(), SHANGHAI) == null,
                "completion predating the pending row cannot close");
    }

    private static ApprovalReceipts.Original original(long id, String key, String body, long time) {
        return new ApprovalReceipts.Original(id, key, body, time);
    }

    private static void require(boolean valid, String detail) {
        if (!valid) throw new AssertionError(detail);
    }
}
