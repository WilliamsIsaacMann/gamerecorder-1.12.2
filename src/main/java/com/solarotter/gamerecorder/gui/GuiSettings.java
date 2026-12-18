package com.solarotter.gamerecorder.gui;

import com.solarotter.gamerecorder.audio.AudioCapture;
import com.solarotter.gamerecorder.config.RecorderConfig;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class GuiSettings extends GuiScreen {

    private static final String[] ENCODERS = {"auto", "libx264", "h264_videotoolbox",
            "h264_nvenc", "h264_qsv"};
    private static final String[] CHAT_FILTERS = {"all", "player", "mine", "none"};
    private static final String[] MODES = {"events", "screen", "both"};
    private static final String[] AUDIO_SOURCES = {"events", "device"};
    private static final int[] BITRATES = {4000, 6000, 8000, 12000, 16000};
    private static final int[][] RESOLUTIONS = {{1280, 720}, {1920, 1080}};

    private final List<String> audioOptions = new ArrayList<>();
    private GuiButton encoderButton;
    private GuiButton audioButton;
    private GuiButton bitrateButton;
    private GuiButton resolutionButton;
    private GuiButton chatButton;
    private GuiButton modeButton;
    private GuiButton autoButton;
    private GuiButton audioSourceButton;

    @Override
    public void initGui() {
        audioOptions.clear();
        audioOptions.add("none");
        audioOptions.add("auto");
        audioOptions.addAll(AudioCapture.listCaptureDevices());

        buttonList.clear();
        int centerX = width / 2;
        encoderButton = new GuiButton(1, centerX - 150, 56, 300, 20, "");
        audioButton = new GuiButton(2, centerX - 150, 82, 300, 20, "");
        bitrateButton = new GuiButton(3, centerX - 150, 108, 300, 20, "");
        resolutionButton = new GuiButton(4, centerX - 150, 134, 300, 20, "");
        chatButton = new GuiButton(5, centerX - 150, 160, 300, 20, "");
        modeButton = new GuiButton(6, centerX - 150, 186, 300, 20, "");
        autoButton = new GuiButton(7, centerX - 150, 212, 300, 20, "");
        audioSourceButton = new GuiButton(9, centerX - 150, 238, 300, 20, "");
        buttonList.add(encoderButton);
        buttonList.add(audioButton);
        buttonList.add(bitrateButton);
        buttonList.add(resolutionButton);
        buttonList.add(chatButton);
        buttonList.add(modeButton);
        buttonList.add(autoButton);
        buttonList.add(audioSourceButton);
        buttonList.add(new GuiButton(8, centerX - 150, height - 40, 300, 20, "Done"));
        refreshLabels();
    }

    private void refreshLabels() {
        encoderButton.displayString = "Encoder: " + RecorderConfig.encoder;
        audioButton.displayString = "Audio: " + RecorderConfig.audioDevice;
        bitrateButton.displayString = "Bitrate: " + RecorderConfig.videoBitrateKbps + " kbps";
        resolutionButton.displayString = "Resolution: " + RecorderConfig.resolutionLabel();
        chatButton.displayString = "Chat in recordings: " + RecorderConfig.chatFilter;
        modeButton.displayString = "Mode: " + RecorderConfig.recordMode
                + ("events".equalsIgnoreCase(RecorderConfig.recordMode)
                ? " (ReplayMod .mcpr)"
                : "screen".equalsIgnoreCase(RecorderConfig.recordMode)
                ? " (MP4 + audio)" : " (MP4 + replay)");
        autoButton.displayString = "Auto-record on world join: "
                + (RecorderConfig.autoRecord ? "ON" : "OFF");
        audioSourceButton.displayString = "Audio source: " + RecorderConfig.audioSource
                + ("events".equalsIgnoreCase(RecorderConfig.audioSource)
                ? " (Minecraft sounds)" : " (loopback device)");
    }

    @Override
    protected void actionPerformed(GuiButton button) {
        switch (button.id) {
            case 1:
                RecorderConfig.encoder = cycle(Arrays.asList(ENCODERS), RecorderConfig.encoder);
                break;
            case 2:
                RecorderConfig.audioDevice = cycle(audioOptions, RecorderConfig.audioDevice);
                break;
            case 3:
                RecorderConfig.videoBitrateKbps = cycleInt(BITRATES,
                        RecorderConfig.videoBitrateKbps);
                break;
            case 4:
                cycleResolution();
                break;
            case 5:
                RecorderConfig.chatFilter = cycle(Arrays.asList(CHAT_FILTERS),
                        RecorderConfig.chatFilter);
                break;
            case 6:
                RecorderConfig.recordMode = cycle(Arrays.asList(MODES),
                        RecorderConfig.recordMode);
                break;
            case 7:
                RecorderConfig.autoRecord = !RecorderConfig.autoRecord;
                break;
            case 9:
                RecorderConfig.audioSource = cycle(Arrays.asList(AUDIO_SOURCES),
                        RecorderConfig.audioSource);
                break;
            case 8:
                mc.displayGuiScreen(new GuiRecorder());
                return;
            default:
                return;
        }
        RecorderConfig.save();
        refreshLabels();
    }

    private void cycleResolution() {
        int index = 0;
        for (int i = 0; i < RESOLUTIONS.length; i++) {
            if (RESOLUTIONS[i][0] == RecorderConfig.width
                    && RESOLUTIONS[i][1] == RecorderConfig.height) {
                index = i;
                break;
            }
        }
        index = (index + 1) % RESOLUTIONS.length;
        RecorderConfig.width = RESOLUTIONS[index][0];
        RecorderConfig.height = RESOLUTIONS[index][1];
    }

    private static String cycle(List<String> options, String current) {
        if (options.isEmpty()) {
            return current;
        }
        for (int i = 0; i < options.size(); i++) {
            if (options.get(i).equalsIgnoreCase(current)) {
                return options.get((i + 1) % options.size());
            }
        }
        return options.get(0);
    }

    private static int cycleInt(int[] options, int current) {
        for (int i = 0; i < options.length; i++) {
            if (options[i] == current) {
                return options[(i + 1) % options.length];
            }
        }
        return options[0];
    }

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        drawDefaultBackground();
        drawCenteredString(fontRenderer, "Game Recorder Settings", width / 2, 20, 0xFFFFFF);
        drawCenteredString(fontRenderer,
                "Audio needs a loopback device (BlackHole on macOS, Stereo Mix on Windows).",
                width / 2, height - 62, 0x777777);
        drawCenteredString(fontRenderer,
                "A microphone is never selected automatically.",
                width / 2, height - 52, 0x777777);
        super.drawScreen(mouseX, mouseY, partialTicks);
    }

    @Override
    public boolean doesGuiPauseGame() {
        return false;
    }
}
