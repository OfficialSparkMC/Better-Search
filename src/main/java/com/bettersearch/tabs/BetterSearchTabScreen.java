package com.bettersearch.tabs;

import com.bettersearch.BetterSearchAddon;
import com.bettersearch.modules.BetterSearchModule;
import com.bettersearch.search.ModuleSearch;
import com.bettersearch.search.UsageTracker;
import meteordevelopment.meteorclient.events.meteor.ActiveModulesChangedEvent;
import meteordevelopment.meteorclient.events.meteor.ModuleBindChangedEvent;
import meteordevelopment.meteorclient.gui.GuiTheme;
import meteordevelopment.meteorclient.gui.renderer.GuiRenderer;
import meteordevelopment.meteorclient.gui.tabs.Tab;
import meteordevelopment.meteorclient.gui.tabs.TabScreen;
import meteordevelopment.meteorclient.gui.utils.Cell;
import meteordevelopment.meteorclient.gui.widgets.WLabel;
import meteordevelopment.meteorclient.gui.widgets.WWidget;
import meteordevelopment.meteorclient.gui.widgets.WKeybind;
import meteordevelopment.meteorclient.gui.widgets.containers.WHorizontalList;
import meteordevelopment.meteorclient.gui.widgets.containers.WSection;
import meteordevelopment.meteorclient.gui.widgets.containers.WVerticalList;
import meteordevelopment.meteorclient.gui.widgets.containers.WView;
import meteordevelopment.meteorclient.gui.widgets.input.WTextBox;
import meteordevelopment.meteorclient.gui.widgets.pressable.WButton;
import meteordevelopment.meteorclient.gui.widgets.pressable.WCheckbox;
import meteordevelopment.meteorclient.systems.config.Config;
import meteordevelopment.meteorclient.systems.modules.Category;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.utils.misc.NbtUtils;
import meteordevelopment.meteorclient.utils.render.color.Color;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.nbt.CompoundTag;

import java.util.Optional;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import static com.mojang.blaze3d.platform.InputConstants.*;

/**
 * Modern, clean, fixed (non-draggable) Navigator tab, Wurst-style.
 * Rows are built from Meteor's own proven widgets (native look, native clicks,
 * active styling included) — no custom rendering and no custom click state,
 * so there is nothing that can desync, go stale, or draw artifacts.
 * Empty query shows the FULL module list grouped by category; typing filters
 * to a flat ranked list. Left-click toggles, right-click opens settings
 * inline (locked) or classic draggable window (toggleable).
 * Keyboard: Up/Down + Enter + Right. Opens with Right-Ctrl.
 */
public class BetterSearchTabScreen extends TabScreen {
    private WTextBox searchBox;
    private WLabel statusLabel;
    private WDragPanel panel;
    private Cell<WDragPanel> panelCell;
    /** Last applied panel placement, to relayout only when the setting changes. */
    private boolean panelCentered = false;
    private WView scroll;
    private Cell<WView> scrollCell;
    private WVerticalList list;
    /** Inline settings menu lives here so the search list (and its scroll) stay intact. */
    private WView menuScroll;
    private Cell<WView> menuScrollCell;
    private WVerticalList menuList;

    /** Flat list in display order for keyboard nav (grouped mode is flattened). */
    private List<ModuleSearch.Result> current = List.of();
    private int selected = 0;

    /** Non-null while inline (locked) settings are open. */
    private Module inlineModule = null;

    /** Last right-clicked module — marked in the list. */
    private Module outlinedModule = null;

    /** Last query that was fully sorted; same-query rebuilds keep order stable. */
    private String lastQuery = null;

    /** Dedicated holder for inline settings so Settings.tick() can only rebuild settings, never our view. */
    private WVerticalList inlineSettingsHolder = null;

    /** Inline bind editor + active box, kept live via Meteor's change events (like its own screen). */
    private WKeybind inlineKeybind = null;
    private WCheckbox inlineActiveBox = null;

    /** Status line text before the inline menu opened, restored when it closes. */
    private String statusBeforeInline = "";

    /** Session-persistent drag offset for the panel. */
    private static double savedDragX = 0;
    private static double savedDragY = 0;

    public BetterSearchTabScreen(GuiTheme theme, Tab tab) {
        super(theme, tab);
    }

    /** Fixed panel that can optionally be dragged (no WWindow, no movable-window style). */
    private static class WDragPanel extends WVerticalList {
        double dragX;
        double dragY;

        @Override
        protected void onCalculateWidgetPositions() {
            super.onCalculateWidgetPositions();
            if (dragX != 0 || dragY != 0) {
                for (meteordevelopment.meteorclient.gui.utils.Cell<?> cell : cells) {
                    cell.move(dragX, dragY);
                }
            }
        }
    }

    /** Thin drag handle shown only when draggable-panel is on. */
    private WDragHandle dragHandle = null;
    private boolean draggingPanel = false;
    private double lastMoveX, lastMoveY;
    private boolean hasLastMove = false;

    private static class WDragHandle extends WWidget {
        @Override
        protected void onCalculateSize() {
            width = theme.scale(480);
            double minWidth = theme.scale(this.minWidth);
            if (width < minWidth) width = minWidth;
            height = theme.textHeight() + theme.scale(10);
        }

        @Override
        protected void onRender(meteordevelopment.meteorclient.gui.renderer.GuiRenderer renderer, double mouseX, double mouseY, double delta) {
            String s = mouseOver ? "Better Search — dragging" : "Better Search — drag me";
            double tw = theme.textWidth(s);
            renderer.text(s, x + width / 2 - tw / 2, y + theme.scale(5),
                mouseOver ? theme.textColor() : theme.textSecondaryColor(), false);
        }
    }

    @Override
    public void initWidgets() {
        // Fixed modern panel: centered, customizable width, optionally draggable (no WWindow).
        panel = new WDragPanel();
        panel.theme = theme;
        panel.spacing = 6;
        // Default: pinned to the top under the Meteor top bar. "center-panel" moves it
        // to the middle of the screen for setups where the top is awkward to use.
        panelCentered = config() != null && config().centerPanel.get();
        // A leftover drag offset from earlier in the session would keep the panel
        // off-center even after switching placement, so drop it when centering.
        if (panelCentered) {
            savedDragX = 0;
            savedDragY = 0;
        }
        panelCell = add(panel).centerX();
        if (panelCentered) panelCell.centerY();
        else panelCell.top().marginTop(46);
        panel.minWidth = 500;
        panel.dragX = savedDragX;
        panel.dragY = savedDragY;

        BetterSearchModule cfg = config();
        if (cfg != null && cfg.draggablePanel.get()) {
            dragHandle = new WDragHandle();
            dragHandle.theme = theme;
            panel.add(dragHandle).expandX().widget();
        } else {
            dragHandle = null;
        }

        searchBox = panel.add(theme.textBox("", "Search modules... (Right-Ctrl to open)")).expandX().widget();
        searchBox.setFocused(true);
        searchBox.minWidth = 480;
        searchBox.action = () -> {
            selected = 0;
            // Typing while inline leaves the settings; otherwise just filter.
            // Always rebuild afterwards so the list matches the new query.
            if (inlineModule != null) closeInline();
            refreshResults();
        };

        statusLabel = panel.add(theme.label("")).expandX().widget();
        try {
            statusLabel.color(theme.textSecondaryColor());
        } catch (Exception ignored) {}

        // Scrollable results (shared renderer, scrollbar visible). Search box stays above it.
        scroll = theme.view();
        scroll.scrollOnlyWhenMouseOver = false;
        scroll.hasScrollBar = true;
        scrollCell = panel.add(scroll).expandX();

        list = theme.verticalList();
        list.spacing = 2;
        scroll.add(list).expandX().widget();

        // Inline settings menu lives in its own view. It is kept OUT of the panel
        // until a module is right-clicked: Meteor's layout counts hidden widgets
        // too (only rendering checks `visible`), so hiding the results view would
        // leave a phantom full-height gap that pushes the menu off-screen.
        menuScroll = theme.view();
        menuScroll.theme = theme;
        menuScroll.scrollOnlyWhenMouseOver = false;
        menuScroll.hasScrollBar = true;

        menuList = theme.verticalList();
        menuList.spacing = 2;
        menuScroll.add(menuList).expandX().widget();

        applyViewCaps();

        refreshResults();

        // Cursor first: focus search immediately so typing filters instantly
        searchBox.setFocused(true);
        try {
            searchBox.setCursorMax();
        } catch (Exception ignored) {}
    }

    /** Cap both views so the panel always fits on screen; the rest scrolls. */
    private void applyViewCaps() {
        double windowH = meteordevelopment.meteorclient.utils.Utils.getWindowHeight();
        double listCap = Math.max(theme.scale(120), windowH - theme.scale(300));
        double menuCap = Math.max(theme.scale(120), windowH - theme.scale(340));
        if (scroll != null) scroll.maxHeight = listCap;
        if (menuScroll != null) menuScroll.maxHeight = menuCap;
    }

    private BetterSearchModule config() {
        return Modules.get().get(BetterSearchModule.class);
    }

    private int appearancePanelWidth(BetterSearchModule cfg) {
        return cfg != null ? cfg.panelWidth.get() : 500;
    }

    private void refreshResults() {
        if (list == null || searchBox == null) return;

        BetterSearchModule cfg = config();

        // Live placement switch (top <-> center) without reopening the screen
        if (panelCell != null && cfg != null) {
            boolean center = cfg.centerPanel.get();
            if (center != panelCentered) {
                panelCentered = center;
                if (center) {
                    // Clear any session drag offset so the panel is truly centered
                    savedDragX = 0;
                    savedDragY = 0;
                    panel.dragX = 0;
                    panel.dragY = 0;
                    panelCell.centerY();
                } else {
                    panelCell.top().marginTop(46);
                }
                invalidate();
            }
        }

        // Customizable sizes (also applied in inline mode so layout stays stable)
        int panelWidth = appearancePanelWidth(cfg);
        int rowGap = cfg != null ? cfg.rowGap.get() : 2;
        boolean showStatus = cfg == null || cfg.showStatus.get();
        if (panel != null) panel.minWidth = panelWidth;
        searchBox.minWidth = Math.max(200, panelWidth - 20);
        list.spacing = rowGap;
        if (statusLabel != null) statusLabel.visible = showStatus;

        if (inlineModule != null) {
            // Inline menu lives in its own container; leave the list untouched so
            // selection, order and scroll survive.
            showInline();
            return;
        }

        int max = cfg != null ? cfg.maxResults.get() : 100;
        boolean desc = cfg == null || cfg.searchDescriptions.get();
        boolean sett = cfg == null || cfg.searchSettings.get();
        boolean tags = cfg == null || cfg.searchTags.get();
        boolean learn = cfg == null || cfg.learnUsage.get();

        String query = searchBox.get().trim();
        // Remember the selected module so rebuilds keep selection on it (not the index)
        Module keepSel = (selected >= 0 && selected < current.size()) ? current.get(selected).module() : null;
        boolean sameQuery = query.equals(lastQuery);
        java.util.Map<Module, Integer> prevOrder = null;
        if (sameQuery) {
            prevOrder = new java.util.HashMap<>();
            for (int i = 0; i < current.size(); i++) prevOrder.put(current.get(i).module(), i);
        }
        lastQuery = query;

        list.clear();

        if (query.isEmpty()) {
            refreshGrouped(learn, prevOrder);
        } else {
            refreshFiltered(query, max, desc, sett, tags, learn, prevOrder);
        }

        if (selected >= current.size()) selected = Math.max(0, current.size() - 1);
        if (current.isEmpty()) selected = 0;
        // Restore selection onto the same module when it is still shown
        if (sameQuery && keepSel != null) {
            for (int i = 0; i < current.size(); i++) {
                if (current.get(i).module() == keepSel) {
                    selected = i;
                    break;
                }
            }
        }

        // Cursor first: keep the text caret in the search box after every rebuild
        // Harmless when already focused — does not move the caret.
        searchBox.setFocused(true);
    }

    /** Empty query: FULL module list grouped by category (Wurst shows everything with category). */
    private void refreshGrouped(boolean learn, java.util.Map<Module, Integer> prevOrder) {
        BetterSearchModule cfg = config();
        int columns = cfg != null ? Math.max(1, Math.min(3, cfg.columns.get())) : 1;

        List<ModuleSearch.Result> flat = new ArrayList<>();

        for (Category category : Modules.loopCategories()) {
            List<Module> group = new ArrayList<>();
            for (Module m : Modules.get().getGroup(category)) {
                if (Config.get().hiddenModules.get().contains(m)) continue;
                group.add(m);
            }
            if (group.isEmpty()) continue;

            if (prevOrder != null) {
                // Same query: keep previous order (toggles must not reshuffle the list)
                group.sort(Comparator
                    .comparingInt((Module m) -> prevOrder.getOrDefault(m, Integer.MAX_VALUE))
                    .thenComparing(m -> m.title, String.CASE_INSENSITIVE_ORDER));
            } else {
                group.sort(Comparator
                    .comparingInt((Module m) -> learn ? -UsageTracker.getCount(m) : 0)
                    .thenComparing(m -> m.title, String.CASE_INSENSITIVE_ORDER));
            }

            // Category header
            WLabel header = list.add(theme.label(category.name, true)).expandX().widget();
            try {
                header.color(theme.textSecondaryColor());
            } catch (Exception ignored) {}

            List<ModuleSearch.Result> results = new ArrayList<>();
            for (Module m : group) {
                results.add(new ModuleSearch.Result(m, m.title, 0, UsageTracker.getCount(m)));
            }

            if (columns <= 1) {
                for (ModuleSearch.Result r : results) {
                    flat.add(r);
                    addRow(r, flat.size() - 1, false);
                }
            } else {
                int base = flat.size();
                flat.addAll(results);
                addGrid(results, base);
            }
        }

        current = flat;
        if (statusLabel != null) {
            statusLabel.set(flat.size() + " modules • grouped by category");
        }

        WLabel footer = list.add(theme.label("Right-Ctrl to reopen • left toggle • right settings")).expandX().widget();
        try {
            footer.color(theme.textSecondaryColor());
        } catch (Exception ignored) {}
    }

    /** Non-empty query: flat fuzzy-ranked list with category shown per row (Wurst-style). */
    private void refreshFiltered(String query, int max, boolean desc, boolean sett, boolean tags, boolean learn, java.util.Map<Module, Integer> prevOrder) {
        BetterSearchModule cfg = config();
        int columns = cfg != null ? Math.max(1, Math.min(3, cfg.columns.get())) : 1;

        List<ModuleSearch.Result> found = ModuleSearch.search(query, desc, sett, tags, max);
        if (prevOrder != null) {
            // Same query: keep previous order (toggles must not reshuffle the list)
            found = found.stream()
                .sorted((a, b) -> {
                    int c = Integer.compare(a.score(), b.score());
                    if (c != 0) return c;
                    int po = Integer.compare(
                        prevOrder.getOrDefault(a.module(), Integer.MAX_VALUE),
                        prevOrder.getOrDefault(b.module(), Integer.MAX_VALUE));
                    if (po != 0) return po;
                    return a.module().title.compareToIgnoreCase(b.module().title);
                })
                .toList();
        } else if (!learn) {
            found = found.stream()
                .sorted((a, b) -> {
                    int c = Integer.compare(a.score(), b.score());
                    if (c != 0) return c;
                    return a.module().title.compareToIgnoreCase(b.module().title);
                })
                .toList();
        }
        current = found;

        if (statusLabel != null) {
            if (found.isEmpty()) {
                statusLabel.set("No results for \"" + query + "\"");
            } else {
                ModuleSearch.Result best = found.get(Math.min(selected, found.size() - 1));
                statusLabel.set(found.size() + " results • selected: " + best.module().title + " (Enter toggle, Right settings)");
            }
        }

        if (found.isEmpty()) return;

        if (columns <= 1) {
            for (int i = 0; i < found.size(); i++) {
                addRow(found.get(i), i, true);
            }
        } else {
            addGrid(found, 0);
        }
    }

    private CardBack makeRow(ModuleSearch.Result r, int flatIndex, boolean showCategory, boolean forceMark) {
        BetterSearchModule cfg = config();
        CardBack card = new CardBack(theme);
        card.selected = flatIndex == selected;
        card.outlined = forceMark || (r.module() == outlinedModule && (cfg == null || cfg.inlineOutline.get()));
        card.pad = cfg != null ? cfg.cardPadding.get() : 2;
        card.radius = cfg != null ? cfg.cornerRadius.get() : 6;

        WHorizontalList row = theme.horizontalList();
        row.spacing = cfg != null ? cfg.rowInnerGap.get() : 4;

        boolean isSel = flatIndex == selected;

        // Meteor's own module widget: native look, native clicks, live active styling
        WWidget modWidget = theme.module(r.module());
        int uses = UsageTracker.getCount(r.module());
        boolean active = r.module().isActive();
        modWidget.tooltip = r.matchedText()
            + "  [" + r.module().category.name + "]  (" + (active ? "ON" : "OFF") + ")"
            + "\n" + r.module().description
            + (uses > 0 ? "\nUsed " + uses + "x" : "")
            + "\nLeft-click toggle • Right-click settings";
        row.add(modWidget).expandX();

        // Simple enabled indicator on the right: ON/OFF, plus category when on.
        String meta = active ? "ON" : "OFF";
        if (showCategory && (cfg == null || cfg.showCategory.get())) {
            meta = r.module().category.name + " · " + meta;
        }
        WLabel metaLabel = row.add(theme.label(meta)).right().widget();
        try {
            metaLabel.color(active ? Color.GREEN : theme.textSecondaryColor());
        } catch (Exception ignored) {}

        card.add(row).expandX().widget();
        card.onSettings = () -> openModuleSettings(r.module());
        return card;
    }

    /** Instant visible feedback for a toggle (proves the click landed). */
    void flashToggled(Module m) {
        if (statusLabel != null) {
            statusLabel.set("Toggled " + m.title + " " + (m.isActive() ? "ON" : "OFF"));
        }
    }

    private void addRow(ModuleSearch.Result r, int index, boolean showCategory) {
        list.add(makeRow(r, index, showCategory, false)).expandX().widget();
    }

    /** Multiple modules per line: grid rows with N compact cards each. */
    private void addGrid(List<ModuleSearch.Result> results, int baseIndex) {
        BetterSearchModule cfg = config();
        int columns = Math.max(2, Math.min(3, cfg != null ? cfg.columns.get() : 2));
        int innerGap = cfg != null ? cfg.rowInnerGap.get() : 4;

        for (int i = 0; i < results.size(); i += columns) {
            WHorizontalList row = theme.horizontalList();
            row.spacing = innerGap;

            for (int j = 0; j < columns && i + j < results.size(); j++) {
                ModuleSearch.Result r = results.get(i + j);
                // Compact grid cells: no meta text (tooltip carries details)
                row.add(makeRow(r, baseIndex + i + j, false, false)).expandX().widget();
            }

            list.add(row).expandX().widget();
        }
    }

    // Inline (locked, non-draggable) settings

    private void openModuleSettings(Module m) {
        BetterSearchModule cfg = config();
        boolean inline = cfg == null || cfg.inlineSettings.get();
        outlinedModule = m;
        BetterSearchAddon.LOG.info("[BetterSearch] right-click on {} (inline={}, outline={})",
            m.name, inline, cfg == null || cfg.inlineOutline.get());
        if (!inline) {
            UsageTracker.record(m);
            UsageTracker.save();
            meteordevelopment.meteorclient.MeteorClient.mc.gui.setScreen(new OutlinedModuleScreen(theme, m));
            return;
        }
        UsageTracker.record(m);
        UsageTracker.save();
        openInline(m);
    }

    private void openInline(Module m) {
        inlineModule = m;
        inlineSettingsHolder = null;
        BetterSearchAddon.LOG.info("[BetterSearch] inline OPEN for {}", m.name);
        showInline();
    }

    private void closeInline() {
        BetterSearchAddon.LOG.info("[BetterSearch] inline CLOSE");
        inlineModule = null;
        inlineSettingsHolder = null;
        inlineKeybind = null;
        inlineActiveBox = null;
        // Real layout swap back: menu view cell out, results view cell back in.
        if (menuList != null) menuList.clear();
        if (menuScrollCell != null) {
            panel.remove(menuScrollCell);
            menuScrollCell = null;
        }
        if (scrollCell == null && panel != null) {
            scrollCell = panel.add(scroll).expandX();
            applyViewCaps();
        }
        if (statusLabel != null) statusLabel.set(statusBeforeInline);
        searchBox.setFocused(true);
    }

    private boolean copyModuleConfig(Module m) {
        return NbtUtils.toClipboard(m.toTag());
    }

    private boolean pasteModuleConfig(Module m) {
        CompoundTag tag = NbtUtils.fromClipboard();
        if (tag == null) return false;

        String name = tag.getStringOr("name", "");
        if (!name.isEmpty() && !name.equals(m.name)) return false;

        // Full module config (module.toTag() format).
        CompoundTag source = m.toTag();
        boolean full = source != null;
        if (full) {
            for (String key : source.keySet()) {
                if (!tag.contains(key)) {
                    full = false;
                    break;
                }
            }
        }
        if (full) {
            m.fromTag(tag);
            return true;
        }

        // Fallback: Meteor ModuleScreen format (name + settings only).
        Optional<CompoundTag> settings = tag.getCompound("settings");
        if (settings.isPresent()) {
            m.settings.fromTag(settings.get());
            return true;
        }

        return false;
    }

    private void showInline() {
        Module m = inlineModule;
        if (m == null || menuList == null || menuScroll == null) return;
        // Real layout swap: results view cell out, menu view cell in. (Toggling
        // `visible` is not enough — hidden widgets still count towards the
        // panel's layout height, which is what pushed the menu off-screen.)
        if (menuScrollCell == null) {
            if (scrollCell != null) {
                panel.remove(scrollCell);
                scrollCell = null;
            }
            menuScrollCell = panel.add(menuScroll).expandX();
            applyViewCaps();
            if (statusLabel != null) {
                statusBeforeInline = statusLabel.get();
                statusLabel.set("Settings: " + m.title + " — Esc for list, or type to search");
            }
        }
        menuList.clear();

        BetterSearchModule cfg = config();
        CardBack menu = new CardBack(theme);
        menu.pad = cfg != null ? cfg.cardPadding.get() + 2 : 4;
        menu.radius = cfg != null ? cfg.cornerRadius.get() : 6;
        menu.spacing = 4;
        menuList.add(menu).expandX().widget();

        WHorizontalList top = theme.horizontalList();
        top.spacing = 4;
        WButton back = theme.button("Back");
        back.action = this::closeInline;
        top.add(back).widget();
        top.add(theme.label(m.title, true)).expandX().widget();

        WButton copy = theme.button("Copy");
        copy.tooltip = "Copy this module's config to clipboard.";
        copy.action = () -> {
            if (copyModuleConfig(m)) {
                if (statusLabel != null) {
                    statusBeforeInline = "Copied config: " + m.title;
                    statusLabel.set(statusBeforeInline);
                }
            } else if (statusLabel != null) {
                statusLabel.set("Failed to copy config: " + m.title);
            }
        };
        top.add(copy).right().widget();

        WButton paste = theme.button("Paste");
        paste.tooltip = "Paste module config from clipboard.";
        paste.action = () -> {
            if (pasteModuleConfig(m)) {
                // Rebuild menu so settings/keybind/active reflect the pasted values.
                showInline();
                if (statusLabel != null) {
                    statusBeforeInline = "Pasted config: " + m.title;
                    statusLabel.set(statusBeforeInline);
                }
            } else if (statusLabel != null) {
                statusLabel.set("Clipboard has no valid config for " + m.title + ".");
            }
        };
        top.add(paste).right().widget();

        inlineActiveBox = theme.checkbox(m.isActive());
        inlineActiveBox.action = () -> {
            if (m.isActive() != inlineActiveBox.checked) {
                m.toggle();
                UsageTracker.record(m);
                UsageTracker.save();
            }
        };
        top.add(inlineActiveBox).right().widget();
        menu.add(top).expandX().widget();

        WLabel desc = menu.add(theme.label(m.description)).expandX().widget();
        try {
            desc.color(theme.textSecondaryColor());
        } catch (Exception ignored) {}

        // Context row for the right-clicked module, always marked.
        menu.add(makeRow(new ModuleSearch.Result(m, m.title, 0, UsageTracker.getCount(m)), -1, true, true)).expandX().widget();

        menu.add(theme.label("Locked in Better Search (non-draggable)")).expandX().widget();
        // Dedicated holder: Settings.tick() clears + rebuilds its container on the first
        // tick (visibility pass), so it must never be our shared list.
        inlineSettingsHolder = theme.verticalList();
        inlineSettingsHolder.add(theme.settings(m.settings)).expandX().widget();
        menu.add(inlineSettingsHolder).expandX().widget();

        // Bind section (mirrors Meteor's module screen so binds can be edited inline).
        WSection bindSection = theme.section("Bind", true);
        menu.add(bindSection).expandX().widget();

        WHorizontalList bind = bindSection.add(theme.horizontalList()).expandX().widget();
        bind.add(theme.label("Bind: "));
        inlineKeybind = bind.add(theme.keybind(m.keybind)).expandX().widget();
        inlineKeybind.actionOnSet = () -> Modules.get().setModuleToBind(m);
        WButton bindReset = bind.add(theme.button(GuiRenderer.RESET)).expandCellX().right().widget();
        bindReset.action = inlineKeybind::resetBind;
        bindReset.tooltip = "Reset";

        WHorizontalList tobr = bindSection.add(theme.horizontalList()).widget();
        tobr.add(theme.label("Toggle on bind release: "));
        WCheckbox tobrC = tobr.add(theme.checkbox(m.toggleOnBindRelease)).widget();
        tobrC.action = () -> m.toggleOnBindRelease = tobrC.checked;

        WHorizontalList cf = bindSection.add(theme.horizontalList()).widget();
        cf.add(theme.label("Chat Feedback: "));
        WCheckbox cfC = cf.add(theme.checkbox(m.chatFeedback)).widget();
        cfC.action = () -> m.chatFeedback = cfC.checked;

        BetterSearchAddon.LOG.info("[BetterSearch] inline SHOW menu for {}", m.name);
    }

    // Same live refresh Meteor's own module screen does: the bind value is set
    // globally on capture, and these events tell the open view to repaint.
    @EventHandler
    private void onModuleBindChanged(ModuleBindChangedEvent event) {
        if (inlineModule != null && event.module == inlineModule && inlineKeybind != null) {
            inlineKeybind.reset();
        }
    }

    @EventHandler
    private void onActiveModulesChanged(ActiveModulesChangedEvent event) {
        if (inlineModule != null && inlineActiveBox != null) {
            inlineActiveBox.checked = inlineModule.isActive();
        }
    }

    @Override
    public void tick() {
        super.tick();
        if (inlineModule != null && inlineSettingsHolder != null) {
            try {
                inlineModule.settings.tick(inlineSettingsHolder, theme);
            } catch (Exception ignored) {}
        }
    }

    private void moveSelection(int delta) {
        if (inlineModule != null || current.isEmpty()) return;
        selected = Math.floorMod(selected + delta, current.size());
        refreshResults();
    }

    private void toggleSelected() {
        if (inlineModule != null || current.isEmpty() || selected < 0 || selected >= current.size()) return;
        ModuleSearch.Result r = current.get(selected);
        r.module().toggle();
        UsageTracker.record(r.module());
        UsageTracker.save();
        flashToggled(r.module());
    }

    private void openSelectedSettings() {
        if (inlineModule != null || current.isEmpty() || selected < 0 || selected >= current.size()) return;
        openModuleSettings(current.get(selected).module());
    }

    @Override
    public boolean keyPressed(KeyEvent input) {
        int key = input.key();

        if (inlineModule != null) {
            // While capturing a new bind, let the keybind widget receive every key
            boolean binding = false;
            try {
                binding = Modules.get().isBinding();
            } catch (Exception ignored) {}

            // Esc always goes back to the list instead of exiting to the game.
            // Backspace/Delete/Left are never intercepted: they must always edit
            // text (search box or settings), never close the menu.
            if (!binding && key == KEY_ESCAPE) {
                closeInline();
                return true;
            }
            return super.keyPressed(input);
        }

        if (key == KEY_DOWN) {
            moveSelection(1);
            return true;
        }
        if (key == KEY_UP) {
            moveSelection(-1);
            return true;
        }
        if (key == KEY_RETURN || key == KEY_NUMPADENTER) {
            if (!current.isEmpty()) {
                toggleSelected();
                return true;
            }
        }
        if (key == KEY_RIGHT) {
            if (!current.isEmpty()) {
                openSelectedSettings();
                return true;
            }
        }

        return super.keyPressed(input);
    }

    // Screen-level panel dragging (robust: direct move, no relayout fight)

    @Override
    public boolean mouseClicked(MouseButtonEvent click, boolean doubled) {
        if (dragHandle != null) {
            try {
                double s = Math.max(1, meteordevelopment.meteorclient.MeteorClient.mc.getWindow().getGuiScale());
                if (click.button() == MOUSE_BUTTON_LEFT && dragHandle.isOver(click.x() * s, click.y() * s)) {
                    draggingPanel = true;
                    return true;
                }
            } catch (Exception ignored) {}
        }
        // Fresh hover for the whole panel so stationary clicks hit rebuilt widgets
        try {
            double s = Math.max(1, meteordevelopment.meteorclient.MeteorClient.mc.getWindow().getGuiScale());
            if (panel != null) panel.mouseMoved(click.x() * s, click.y() * s, click.x() * s, click.y() * s);
        } catch (Exception ignored) {}
        return super.mouseClicked(click, doubled);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent click) {
        draggingPanel = false;
        return super.mouseReleased(click);
    }

    @Override
    public void mouseMoved(double mouseX, double mouseY) {
        super.mouseMoved(mouseX, mouseY);
        if (draggingPanel && panel != null && hasLastMove) {
            // super() works in scaled widget units, so scale deltas the same way
            double s = meteordevelopment.meteorclient.MeteorClient.mc.getWindow().getGuiScale();
            double nx = clamp(savedDragX + (mouseX - lastMoveX) * s, -420, 420);
            double ny = clamp(savedDragY + (mouseY - lastMoveY) * s, 0, 420);
            panel.move(nx - savedDragX, ny - savedDragY);
            savedDragX = nx;
            savedDragY = ny;
            panel.dragX = nx;
            panel.dragY = ny;
        }
        lastMoveX = mouseX;
        lastMoveY = mouseY;
        hasLastMove = true;
    }

    private static double clamp(double v, double min, double max) {
        return Math.max(min, Math.min(max, v));
    }

    /**
     * Classic draggable Meteor window + a yellow marker on top identifying the
     * module picked from Better Search. Used when inline-settings is OFF
     * (Meteor's own window has no outline API, so we mark it instead).
     */
    public static class OutlinedModuleScreen extends meteordevelopment.meteorclient.gui.screens.ModuleScreen {
        private final Module mod;

        public OutlinedModuleScreen(GuiTheme theme, Module module) {
            super(theme, module);
            this.mod = module;
        }

        @Override
        public void initWidgets() {
            super.initWidgets();
            // Prepend marker so it sits at the very top without disturbing Meteor's layout.
            // (Content cells live in window.view, not window itself.)
            WLabel marker = theme.label("◉ " + mod.title + " — from Better Search");
            try {
                marker.color(meteordevelopment.meteorclient.utils.render.color.Color.WHITE);
            } catch (Exception ignored) {}
            java.util.List<meteordevelopment.meteorclient.gui.utils.Cell<?>> cells =
                new java.util.ArrayList<>(window.view.cells);
            window.clear();
            add(marker).expandX().widget();
            for (meteordevelopment.meteorclient.gui.utils.Cell<?> cell : cells) {
                @SuppressWarnings({"unchecked", "rawtypes"})
                meteordevelopment.meteorclient.gui.utils.Cell raw = cell;
                window.view.cells.add(raw);
            }
            window.invalidate();
        }

        /**
         * Yellow outline around Meteor's outer window.
         * Widget coords are raw pixels, so the outline is drawn with Meteor's raw-pixel
         * renderer from onRenderBefore (the 26.x replacement for the old render() hook).
         * The ring sits entirely outside the window bounds, so the window itself —
         * drawn afterwards — never paints over it.
         */
        @Override
        protected void onRenderBefore(net.minecraft.client.gui.GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
            try {
                double pad = 3, t = 2;
                double x = window.x - pad;
                double y = window.y - pad;
                double w = window.width + pad * 2;
                double h = window.height + pad * 2;
                Color yellow = new Color(255, 212, 0, 255); // proper yellow (was gray 0xFF888888)
                var r2d = meteordevelopment.meteorclient.renderer.Renderer2D.COLOR;
                r2d.begin();
                // Ring sits entirely outside the window bounds, so the window — drawn
                // afterwards — never paints over it
                r2d.quad(x - t, y - t, w + t * 2, t, yellow); // top
                r2d.quad(x - t, y + h, w + t * 2, t, yellow); // bottom
                r2d.quad(x - t, y, t, h, yellow); // left
                r2d.quad(x + w, y, t, h, yellow); // right
                r2d.render();
            } catch (Exception ignored) {}
        }
    }
}
