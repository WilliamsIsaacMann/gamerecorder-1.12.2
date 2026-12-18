package com.solarotter.gamerecorder.gui;

import com.solarotter.gamerecorder.config.RecorderConfig;
import com.solarotter.gamerecorder.encode.Ffmpeg;
import com.solarotter.gamerecorder.recording.RecorderController;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;

import java.io.IOException;

public class GuiRecorder extends GuiScreen {

    private GuiButton recordButton;

    @Override
    public void initGui() {
        buttonList.clear();
        int centerX = width / 2;
        int top = height / 2 - 40;
        recordButton = new GuiButton(1, centerX - 100, top, 200, 20, "Start Recording");
        buttonList.add(recordButton);
        buttonList.add(new GuiButton(2, centerX - 100, top + 24, 200, 20, "Recordings..."));
        buttonList.add(new GuiButton(3, centerX - 100, top + 48, 200, 20, "Settings..."));
        buttonList.add(new GuiButton(4, centerX - 100, top + 84, 200, 20, "Done"));
    }

    @Override
    public void updateScreen() {
        if (recordButton == null) {
            return;
        }
        RecorderController.State state = RecorderController.get().getState();
        switch (state) {
            case RECORDING:
                recordButton.displayString = "Stop Recording";
                recordButton.enabled = true;
                break;
            case STARTING:
                recordButton.displayString = "Starting...";
                recordButton.enabled = false;
                break;
            case FINALIZING:
                recordButton.displayString = "Saving...";
                recordButton.enabled = false;
                break;
            default:
                recordButton.displayString = "Start Recording";
                recordButton.enabled = true;
                break;
        }
    }

    @Override
    protected void actionPerformed(GuiButton button) throws IOException {
        switch (button.id) {
            case 1:
                if (RecorderController.get().isRecording()) {
                    RecorderController.get().stop();
                } else {
                    RecorderController.get().start();
                    mc.displayGuiScreen(null);
                }
                break;
            case 2:
                mc.displayGuiScreen(new GuiRecordings());
                break;
            case 3:
                mc.displayGuiScreen(new GuiSettings());
                break;
            case 4:
                mc.displayGuiScreen(null);
                break;
            default:
                break;
        }
    }

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        drawDefaultBackground();
        drawCenteredString(fontRenderer, "Game Recorder", width / 2, 20, 0xFFFFFF);
        drawCenteredString(fontRenderer, RecorderController.get().statusLine(),
                width / 2, 40, 0xAAAAAA);
        drawCenteredString(fontRenderer,
                RecorderConfig.resolutionLabel() + "  |  ffmpeg: "
                        + (Ffmpeg.available() ? "found" : "missing"),
                width / 2, 56, 0x777777);
        super.drawScreen(mouseX, mouseY, partialTicks);
    }

    @Override
    public boolean doesGuiPauseGame() {
        return false;
    }
}
