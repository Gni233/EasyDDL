package app.luohui.windows;

import app.luohui.core.AgentPrompt;
import app.luohui.core.harness.Harness;
import app.luohui.core.harness.Transcript;
import app.luohui.core.harness.Transport;

import java.time.ZoneId;

/** Wires the shared harness to the Windows model transport and inbox. */
final class HarnessRunner {
    private HarnessRunner() {}

    static Harness.Result run(DesktopModel model, DesktopModel.Configuration config, DesktopInbox inbox,
                              ZoneId zone, String message, String instruction, Transcript transcript, AgentEffort effort,
                              boolean mayRequestEffort) throws Exception {
        var workspace = new HarnessWorkspace(inbox, zone, instruction, mayRequestEffort);
        Transport transport = request -> {
            if (effort != null) {
                request.put("reasoning_effort", effort.parameter()).put("max_tokens", effort.maxTokens);
                request.remove("temperature");
            }
            return model.toolRequest(config, request);
        };
        String guidance = AgentPrompt.effective(inbox.directory(), AgentPrompt.WINDOWS);
        var harness = new Harness(transport, config.model(), workspace, transcript, Harness.Config.defaults(), guidance);
        return harness.run(message);
    }
}
