package app.luohui.windows;

import app.luohui.core.harness.Harness;
import app.luohui.core.harness.Transcript;
import app.luohui.core.harness.Transport;

import java.time.ZoneId;

/** Wires the shared harness to the Windows model transport and inbox. */
final class HarnessRunner {
    private HarnessRunner() {}

    static Harness.Result run(DesktopModel model, DesktopModel.Configuration config, DesktopInbox inbox,
                              ZoneId zone, String message, String instruction, Transcript transcript) throws Exception {
        var workspace = new HarnessWorkspace(inbox, zone, instruction);
        Transport transport = request -> model.toolRequest(config, request);
        var harness = new Harness(transport, config.model(), workspace, transcript, Harness.Config.defaults());
        return harness.run(message);
    }
}
