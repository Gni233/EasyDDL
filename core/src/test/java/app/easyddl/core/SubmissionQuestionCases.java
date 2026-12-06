package app.easyddl.core;

import java.util.List;

public final class SubmissionQuestionCases {
    public static void main(String[] args) throws Exception {
        var optics = target(1, "第2次作业", "光学实验", 101);
        var c2 = target(2, "作业2", "程序设计基础与实验（C语言）", 103);
        var c3 = target(3, "第3次作业", "程序设计基础与实验（C语言）", 104);
        var expired = target(4, "第6次作业", "光学实验", 51);
        var signals = target(5, "期中作业", "信号与系统", 105);
        var targets = List.of(optics, c2, c3, expired, signals);

        var request = SubmissionQuestion.read("我提交了光学和c语言作业，应用自动更新了吗");
        require(request != null, "recognize the user's question without a configured model");
        var results = request.resolve(targets, 80);
        require(results.size() == 2 && results.get(0).options().equals(List.of(optics)) && !results.get(0).choices().choose(),
                "answer a unique current course immediately and exclude older coursework");
        require(results.get(1).options().equals(List.of(c2, c3)) && results.get(1).choices().choose(),
                "ask only for the unresolved course and never guess its most recent assignment");
        var numbered = SubmissionQuestion.read("检查电路作业提交了吗").resolve(targets, 80);
        require(numbered.size() == 1 && numbered.get(0).options().isEmpty(), "renamed or unmatched homework remains unmatched");
        numbered = SubmissionQuestion.read("光学作业和C语言的第二次作业都提交了吗？").resolve(targets, 80);
        require(numbered.size() == 2 && numbered.get(1).options().equals(List.of(c2)), "use course and exact homework ordinal together");
        var namedOnly = target(6, "英语写作：第三次作业", "", 106);
        var simultaneous = SubmissionQuestion.read("同时核对一下光学和英语写作第三次作业的提交状态").resolve(List.of(optics, namedOnly), 80);
        require(simultaneous.size() == 2 && simultaneous.get(1).options().equals(List.of(namedOnly)),
                "read-only batch language and explicit label inside a title work without academic metadata");
        var full = SubmissionQuestion.read("信号与系统和写作作业的提交状态").resolve(targets, 80);
        require(full.size() == 2 && full.get(0).options().equals(List.of(signals)) && full.get(1).options().isEmpty(),
                "preserve conjunction inside an official course title and show other missing targets independently");
        require(SubmissionQuestion.read("作业提交了吗") == null && SubmissionQuestion.read("光学提交了吗，顺便标记为处理") == null,
                "leave broad and mixed changes to their existing paths");

        String paraphrase = "交完了光学和C语言，轻松汇那边有动静吗？";
        require(SubmissionQuestion.read(paraphrase) == null && SubmissionQuestion.mightAskModel(paraphrase), "route conversational status question to model");
        var parsed = SubmissionQuestion.model("fixture", paraphrase, prompt -> {
            var messages = prompt.getJSONArray("messages");
            require(messages.getJSONObject(1).getString("content").contains("光学和c语言") && messages.length() == 2,
                    "send only the question with the schema instructions");
            return "{\"terms\":[\"光学\",\"c语言\"]}";
        });
        require(parsed.resolve(targets, 80).equals(results.stream()
                .map(match -> new SubmissionQuestion.Match(match.term().replace("作业", ""), match.options())).toList()),
                "model-resolved phrases use the same item evidence");
        require(SubmissionQuestion.model("fixture", paraphrase, prompt -> "{\"terms\":[\"量子力学\"]}") == null
                && SubmissionQuestion.model("fixture", paraphrase, prompt -> "{\"terms\":[\"光学\"],\"submitted\":true}") == null,
                "model cannot invent a course or submit a status value");
        System.out.println("PASS named homework questions, independent ambiguity, ordinal identity, and model grounding");
    }

    private static SubmissionQuestion.Target target(long id, String title, String course, long updated) {
        var original = new HomeworkMatch.Original(course, "【" + course + "】" + title, null, true, false);
        return SubmissionQuestion.Target.of(new AgendaSelection.Ref(id, "fixture-" + id), title, course, null, updated, null, List.of(original));
    }

    private static void require(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
    }
}
