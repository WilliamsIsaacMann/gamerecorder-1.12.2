package com.solarotter.gamerecorder.gui;

import com.solarotter.gamerecorder.recording.RecordingEntry;
import com.solarotter.gamerecorder.recording.RecordingsManager;
import com.solarotter.gamerecorder.util.Util;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;

public class GuiConfirmDelete extends GuiScreen {

    private final GuiScreen parent;
    private final RecordingEntry entry;

    public GuiConfirmDelete(GuiScreen parent, RecordingEntry entry) {
        this.parent = parent;
        this.entry = entry;
    }

    @Override
    public void initGui() {
        buttonList.clear();
        buttonList.add(new GuiButton(1, width / 2 - 110, height / 2 + 10, 100, 20, "Delete"));
        buttonList.add(new GuiButton(2, width / 2 + 10, height / 2 + 10, 100, 20, "Cancel"));
    }

    @Override
    protected void actionPerformed(GuiButton button) {
        if (button.id == 1) {
            RecordingsManager.delete(entry);
            mc.displayGuiScreen(new GuiRecordings());
        } else {
            mc.displayGuiScreen(parent);
        }
    }

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        drawDefaultBackground();
        drawCenteredString(fontRenderer, "Delete this recording?", width / 2,
                height / 2 - 30, 0xFFFFFF);
        drawCenteredString(fontRenderer, Util.truncate(entry.name, 50), width / 2,
                height / 2 - 14, 0xAAAAAA);
        super.drawScreen(mouseX, mouseY, partialTicks);
    }

    @Override
    public boolean doesGuiPauseGame() {
        return false;
    }
}
