package com.solarotter.gamerecorder.gui;

import com.solarotter.gamerecorder.recording.RecordingEntry;
import com.solarotter.gamerecorder.recording.RecordingsManager;
import com.solarotter.gamerecorder.util.Util;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

public class GuiRecordings extends GuiScreen {

    private static final int PER_PAGE = 6;

    private final List<RecordingEntry> entries = new ArrayList<>();
    private int page;
    private int selected = -1;
    private volatile String status = "";

    private GuiButton exportButton;
    private GuiButton deleteButton;
    private GuiButton muxButton;

    @Override
    public void initGui() {
        entries.clear();
        entries.addAll(RecordingsManager.list());
        int pages = Math.max(1, (entries.size() + PER_PAGE - 1) / PER_PAGE);
        if (page >= pages) {
            page = pages - 1;
        }
        if (selected >= entries.size()) {
            selected = -1;
        }
        rebuild();
    }

    private void rebuild() {
        buttonList.clear();
        int start = page * PER_PAGE;
        for (int i = 0; i < PER_PAGE; i++) {
            int index = start + i;
            if (index >= entries.size()) {
                break;
            }
            RecordingEntry entry = entries.get(index);
            buttonList.add(new GuiButton(100 + i, width / 2 - 160, 60 + i * 24, 320, 20,
                    Util.truncate(entry.name, 34) + "  (" + Util.formatBytes(entry.size) + ")"));
        }
        int bottom = height - 60;
        buttonList.add(new GuiButton(20, width / 2 - 160, bottom, 60, 20, "Prev"));
        buttonList.add(new GuiButton(21, width / 2 - 95, bottom, 60, 20, "Next"));
        exportButton = new GuiButton(22, width / 2 - 30, bottom, 60, 20, "Export");
        muxButton = new GuiButton(26, width / 2 + 35, bottom, 70, 20, "Mux Audio");
        deleteButton = new GuiButton(23, width / 2 + 110, bottom, 50, 20, "Delete");
        buttonList.add(exportButton);
        buttonList.add(muxButton);
        buttonList.add(deleteButton);
        buttonList.add(new GuiButton(24, width / 2 - 160, height - 34, 150, 20, "Open Folder"));
        buttonList.add(new GuiButton(25, width / 2 + 10, height - 34, 150, 20, "Back"));

        boolean hasSelection = selected >= 0 && selected < entries.size();
        exportButton.enabled = hasSelection;
        deleteButton.enabled = hasSelection;
        muxButton.enabled = hasSelection
                && entries.get(selected).name.toLowerCase().endsWith(".mp4")
                && RecordingsManager.audioSidecar(entries.get(selected)) != null;
    }

    @Override
    protected void actionPerformed(GuiButton button) throws IOException {
        if (button.id >= 100) {
            selected = page * PER_PAGE + (button.id - 100);
            rebuild();
            return;
        }
        switch (button.id) {
            case 20:
                page--;
                rebuild();
                break;
            case 21:
                page++;
                rebuild();
                break;
            case 22:
                exportSelected();
                break;
            case 23:
                if (validSelection()) {
                    mc.displayGuiScreen(new GuiConfirmDelete(this, entries.get(selected)));
                }
                break;
            case 26:
                muxAudio();
                break;
            case 24:
                Util.openFolder(RecordingsManager.recordingsDir());
                break;
            case 25:
                mc.displayGuiScreen(new GuiRecorder());
                break;
            default:
                break;
        }
    }

    private boolean validSelection() {
        return selected >= 0 && selected < entries.size();
    }

    private void exportSelected() {
        if (!validSelection()) {
            return;
        }
        try {
            File exported = RecordingsManager.export(entries.get(selected));
            status = "Exported to " + exported.getName();
        } catch (Exception e) {
            status = "Export failed: " + e.getMessage();
        }
    }

    private void muxAudio() {
        if (!validSelection()) {
            return;
        }
        final RecordingEntry entry = entries.get(selected);
        status = "Muxing audio...";
        Thread thread = new Thread(() -> {
            try {
                File out = RecordingsManager.muxAudio(entry);
                status = "Saved " + out.getName();
            } catch (Exception e) {
                status = "Mux failed: " + e.getMessage();
            }
        }, "GameRecorder-Mux");
        thread.setDaemon(true);
        thread.start();
    }

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        drawDefaultBackground();
        drawCenteredString(fontRenderer, "Recordings", width / 2, 20, 0xFFFFFF);
        if (entries.isEmpty()) {
            drawCenteredString(fontRenderer, "No recordings yet.", width / 2, 80, 0xAAAAAA);
        } else {
            int pages = Math.max(1, (entries.size() + PER_PAGE - 1) / PER_PAGE);
            drawCenteredString(fontRenderer,
                    "Page " + (page + 1) + "/" + pages + "  -  " + entries.size() + " file(s)",
                    width / 2, 40, 0xAAAAAA);
            if (validSelection() && selected / PER_PAGE == page) {
                int row = selected % PER_PAGE;
                drawRect(width / 2 - 162, 58 + row * 24, width / 2 + 162, 82 + row * 24,
                        0x3355FF55);
            }
        }
        if (!status.isEmpty()) {
            drawCenteredString(fontRenderer, status, width / 2, height - 48, 0x55FF55);
        }
        super.drawScreen(mouseX, mouseY, partialTicks);
    }

    @Override
    public boolean doesGuiPauseGame() {
        return false;
    }
}
