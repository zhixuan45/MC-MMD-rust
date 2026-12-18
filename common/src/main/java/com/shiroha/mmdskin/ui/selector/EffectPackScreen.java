package com.shiroha.mmdskin.ui.selector;

import com.shiroha.mmdskin.render.effectpack.EffectPackRuntime;
import com.shiroha.mmdskin.render.effectpack.FxEffect;
import com.shiroha.mmdskin.render.effectpack.FxPackLibrary;
import com.shiroha.mmdskin.render.effectpack.StylePackScreenModel;
import com.shiroha.mmdskin.ui.selector.application.MaterialVisibilityApplicationService;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.function.DoubleConsumer;
import java.util.function.DoubleFunction;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** 效果库选择、StylePack 风格预设切换与微调、异步资源导入和逐目标配置。 */
public final class EffectPackScreen extends Screen {
    private static final List<PresetChip> STYLE_PRESETS = List.of(
            new PresetChip("", "原版", "关闭 StylePack，使用默认 Toon 渲染"),
            new PresetChip("builtin:zzz", "ZZZ", "绝区零风格：高对比赛璐珞 + 深度偏移边缘光 + 局部 PBR"),
            new PresetChip("builtin:hsr", "HSR", "崩坏：星穹铁道风格：柔和3段色阶 + 皮肤 SSS + ACES"),
            new PresetChip("builtin:genshin", "原神", "原神风格：清透暖调 + 2段赛璐珞 + 天使环"),
            new PresetChip("builtin:mmd", "MMD", "传统 MMD 风格：标准 PMX 明暗 + 低边缘光")
    );

    private record PresetChip(String id, String label, String tooltip) { }

    private record TreeRow(String path, int depth, boolean directory, FxEffect effect, String failure) { }

    private final Screen parent;
    private final EffectPackRuntime runtime = EffectPackRuntime.get();
    private final StylePackScreenModel styleModel;
    private EditBox importPath, characters, scenes;
    private int page;
    private boolean importing;
    private boolean styleTuneTab;
    private String importText = "";
    private final java.util.Set<String> expanded = new java.util.HashSet<>();
    private java.util.List<TreeRow> visibleRows = java.util.List.of();
    private FxPackLibrary.Scan displayedScan;
    private List<String> previewMaterialNames = StylePackScreenModel.DEFAULT_PREVIEW_MATERIALS;
    private String status = "支持一键切换 ZZZ/HSR/原神/MMD 预设，或导入 .stylepack.json / .zip / .fx。";

    public EffectPackScreen(Screen parent) {
        super(Component.literal("MMD 效果包与角色风格 (StylePack v1.0)"));
        this.parent = parent;
        this.styleModel = new StylePackScreenModel(runtime.library(), runtime.config(),
                runtime.settings(), runtime.scan(), runtime::save, runtime::reload);
        refreshPreviewMaterialNames();
    }

    private void refreshPreviewMaterialNames() {
        MaterialVisibilityApplicationService materials = ModelSelectorServices.materialVisibility();
        var ctx = materials.createPlayerContext().orElse(null);
        if (ctx != null) {
            var entries = materials.loadMaterials(ctx);
            if (!entries.isEmpty()) {
                previewMaterialNames = entries.stream().map(e -> e.name()).toList();
                return;
            }
        }
        previewMaterialNames = StylePackScreenModel.DEFAULT_PREVIEW_MATERIALS;
    }

    private java.util.List<TreeRow> treeRows() {
        var entries = new java.util.TreeMap<String, TreeRow>();
        for (var effect : runtime.scan().effects()) addTreeEntry(entries, effect.id(), effect, null);
        for (var failure : runtime.scan().failures()) addTreeEntry(entries, failure.file(), null, failure.reason());
        var result = new java.util.ArrayList<TreeRow>();
        for (var row : entries.values()) {
            int slash = row.path().lastIndexOf('/');
            boolean visible = true;
            while (slash >= 0) {
                String parentPath = row.path().substring(0, slash);
                if (!expanded.contains(parentPath)) { visible = false; break; }
                slash = parentPath.lastIndexOf('/');
            }
            if (visible) result.add(row);
        }
        return result;
    }

    private void addTreeEntry(java.util.Map<String, TreeRow> entries, String path, FxEffect effect, String failure) {
        int slash = path.indexOf('/');
        int depth = 0;
        while (slash >= 0) {
            String directory = path.substring(0, slash);
            entries.putIfAbsent(directory + "/", new TreeRow(directory, depth++, true, null, null));
            slash = path.indexOf('/', slash + 1);
        }
        entries.put(path, new TreeRow(path, depth, false, effect, failure));
    }

    private String rowLabel(TreeRow row) {
        String name = row.path().substring(row.path().lastIndexOf('/') + 1);
        return "  ".repeat(row.depth()) + (row.directory() ? (expanded.contains(row.path()) ? "▼ " : "▶ ") : row.failure() != null ? "! " : "  ") + name;
    }

    @Override protected void init() {
        displayedScan = runtime.scan();
        styleModel.refreshFromScan(displayedScan);
        int panel = Math.min(480, width - 16);
        int left = Math.max(8, (width - panel) / 2);

        // 顶部右侧切换：风格微调 / 效果库、材质组合
        addRenderableWidget(Button.builder(Component.literal(styleTuneTab ? "◀ 效果库浏览" : "风格微调滑块"), b -> {
            applySelectors();
            styleTuneTab = !styleTuneTab;
            if (styleTuneTab) refreshPreviewMaterialNames();
            rebuildWidgets();
        }).bounds(left, 5, 92, 18).build());

        addRenderableWidget(Button.builder(Component.literal("材质组合"), b -> {
            applySelectors();
            runtime.save();
            Minecraft.getInstance().setScreen(new MaterialEffectsScreen(this));
        }).bounds(left + panel - 76, 5, 76, 18).build());

        // Row 1 (y=26): StylePack 一键预设条（原版 / ZZZ / HSR / 原神 / MMD）
        int presetCount = STYLE_PRESETS.size();
        int presetGap = 4;
        int presetW = (panel - presetGap * (presetCount - 1)) / presetCount;
        String currentCharId = runtime.settings().characters == null ? "" : runtime.settings().characters;
        for (int i = 0; i < presetCount; i++) {
            PresetChip chip = STYLE_PRESETS.get(i);
            boolean active = chip.id().equals(currentCharId);
            String text = (active ? "✓ " : "") + chip.label();
            int x = left + i * (presetW + presetGap);
            addRenderableWidget(Button.builder(Component.literal(text), b -> {
                applySelectors();
                styleModel.selectPreset(chip.id());
                runtime.save();
                status = styleModel.statusMessage();
                rebuildWidgets();
            }).bounds(x, 26, presetW, 18)
                    .tooltip(Tooltip.create(Component.literal(chip.tooltip()))).build());
        }

        if (styleTuneTab) {
            initStyleTuneWidgets(left, panel);
        } else {
            initLibraryWidgets(left, panel);
        }
    }

    private void initStyleTuneWidgets(int left, int panel) {
        int sliderY = 52;
        int step = 22;
        addRenderableWidget(new StyleSlider(
                left, sliderY, panel, 18,
                styleModel.toonStepsOverride() == 0 ? 0.0 : (styleModel.toonStepsOverride() - 1) / 4.0,
                v -> {
                    int steps = (int) Math.round(v * 4.0);
                    return Component.literal("色阶覆盖: " + (steps <= 0 ? "跟随风格包" : (steps + 1) + " 段"));
                },
                v -> {
                    int steps = (int) Math.round(v * 4.0);
                    styleModel.setToonStepsOverride(steps <= 0 ? 0 : steps + 1);
                }
        ));

        addRenderableWidget(new StyleSlider(
                left, sliderY + step, panel, 18,
                normalize(styleModel.transitionSoftnessScale(), 0.2f, 3.0f),
                v -> Component.literal(String.format(Locale.ROOT, "明暗交界柔和度倍率: %.2fx", denormalize(v, 0.2f, 3.0f))),
                v -> styleModel.setTransitionSoftnessScale(denormalize(v, 0.2f, 3.0f))
        ));

        addRenderableWidget(new StyleSlider(
                left, sliderY + step * 2, panel, 18,
                normalize(styleModel.outlineWidthScale(), 0.0f, 3.0f),
                v -> Component.literal(String.format(Locale.ROOT, "描边宽度倍率: %.2fx", denormalize(v, 0.0f, 3.0f))),
                v -> styleModel.setOutlineWidthScale(denormalize(v, 0.0f, 3.0f))
        ));

        addRenderableWidget(new StyleSlider(
                left, sliderY + step * 3, panel, 18,
                normalize(styleModel.rimIntensityScale(), 0.0f, 3.0f),
                v -> Component.literal(String.format(Locale.ROOT, "边缘光强度倍率: %.2fx", denormalize(v, 0.0f, 3.0f))),
                v -> styleModel.setRimIntensityScale(denormalize(v, 0.0f, 3.0f))
        ));

        addRenderableWidget(new StyleSlider(
                left, sliderY + step * 4, panel, 18,
                normalize(styleModel.exposureScale(), 0.5f, 2.0f),
                v -> Component.literal(String.format(Locale.ROOT, "曝光倍率: %.2fx", denormalize(v, 0.5f, 2.0f))),
                v -> styleModel.setExposureScale(denormalize(v, 0.5f, 2.0f))
        ));

        int bottom = height - 29;
        int btnW = (panel - 12) / 4;
        addRenderableWidget(Button.builder(Component.literal("重置滑块"), b -> {
            styleModel.resetOverrides();
            runtime.save();
            status = styleModel.statusMessage();
            rebuildWidgets();
        }).bounds(left, bottom, btnW, 20).build());

        addRenderableWidget(Button.builder(Component.literal("按材质覆写"), b -> {
            runtime.save();
            Minecraft.getInstance().setScreen(new MaterialEffectsScreen(this));
        }).bounds(left + btnW + 4, bottom, btnW, 20).build());

        addRenderableWidget(Button.builder(Component.literal("保存并应用"), b -> {
            runtime.save();
            status = "已保存并应用 StylePack 参数";
            rebuildWidgets();
        }).bounds(left + (btnW + 4) * 2, bottom, btnW, 20).build());

        addRenderableWidget(Button.builder(Component.literal("完成"), b -> onClose())
                .bounds(left + (btnW + 4) * 3, bottom, btnW, 20).build());
    }

    private void initLibraryWidgets(int left, int panel) {
        importPath = new EditBox(font, left, 49, panel - 62, 18, Component.literal("StylePack / ZIP / FX / 资源目录路径"));
        importPath.setMaxLength(2048);
        importPath.setValue(importText);
        importPath.setHint(Component.literal("输入 .stylepack.json / .zip / .fx / 目录路径"));
        importPath.setResponder(value -> importText = value);
        addRenderableWidget(importPath);
        addRenderableWidget(Button.builder(Component.literal("导入"), b -> importPack()).bounds(left + panel - 58, 49, 58, 18).build());

        characters = new EditBox(font, left + 78, 72, (panel - 88) / 2, 16, Component.literal("人物模型目录名，* 表示全部"));
        characters.setValue(runtime.settings().characterModel);
        addRenderableWidget(characters);
        scenes = new EditBox(font, left + 88 + (panel - 88) / 2, 72, (panel - 88) / 2, 16, Component.literal("场景模型目录名，* 表示全部"));
        scenes.setValue(runtime.settings().sceneModel);
        addRenderableWidget(scenes);

        visibleRows = treeRows();
        int perPage = rows();
        if (page * perPage >= visibleRows.size() && page > 0) page = Math.max(0, (visibleRows.size() - 1) / perPage);
        int from = page * perPage;
        for (int i = from; i < Math.min(from + perPage, visibleRows.size()); i++) {
            var row = visibleRows.get(i);
            int y = 104 + (i - from) * 24;
            String details = row.path() + (row.failure() != null ? "\n未加载: " + row.failure()
                    : row.effect() != null ? "\n" + String.join("\n", row.effect().notes()) : "");
            Button nameButton = Button.builder(Component.literal(font.plainSubstrByWidth(rowLabel(row), Math.max(16, panel - 185))), b -> {
                applySelectors();
                if (row.directory()) {
                    if (!expanded.add(row.path())) expanded.remove(row.path());
                    rebuildWidgets();
                } else {
                    status = details.replace('\n', ' ');
                }
            }).bounds(left, y, Math.max(20, panel - 178), 20)
                    .tooltip(Tooltip.create(Component.literal(details))).build();
            addRenderableWidget(nameButton);
            var effect = row.effect();
            if (effect == null) continue;
            for (int target = 0; target < 3; target++) {
                final int slot = target;
                String selected = target == 0 ? runtime.settings().characters : target == 1 ? runtime.settings().scenes : runtime.settings().world;
                String label = (target == 0 ? "人物" : target == 1 ? "场景" : "世界") + (selected.equals(effect.id()) ? " ✓" : "");
                Button button = Button.builder(Component.literal(label), b -> {
                    applySelectors();
                    String id = selected.equals(effect.id()) ? "" : effect.id();
                    if (slot == 0) runtime.settings().characters = id;
                    else if (slot == 1) runtime.settings().scenes = id;
                    else runtime.settings().world = id;
                    runtime.save();
                    status = effect.id() + " " + String.join(" ", effect.notes());
                    rebuildWidgets();
                }).bounds(left + panel - 174 + target * 58, y, 56, 20)
                        .tooltip(Tooltip.create(Component.literal(details))).build();
                button.active = target == 2 ? effect.supportsWorld() : effect.kind() != FxEffect.Kind.WORLD_GRAPH;
                addRenderableWidget(button);
            }
        }
        int bottom = height - 29;
        int cell = (panel - 20) / 6;
        addRenderableWidget(Button.builder(Component.literal("上一页"), b -> { applySelectors(); page = Math.max(0, page - 1); rebuildWidgets(); }).bounds(left, bottom, cell, 20).build());
        addRenderableWidget(Button.builder(Component.literal("下一页"), b -> { applySelectors(); if ((page + 1) * rows() < visibleRows.size()) page++; rebuildWidgets(); }).bounds(left + cell + 4, bottom, cell, 20).build());
        addRenderableWidget(Button.builder(Component.literal("重载"), b -> {
            applySelectors();
            reloadLibrary("已重载；兼容性报告位于效果包内 import-report.json", null);
        }).bounds(left + (cell + 4) * 2, bottom, cell, 20).build());
        addRenderableWidget(Button.builder(Component.literal("诊断"), b -> {
            var lines = new java.util.ArrayList<>(runtime.problems());
            for (var failure : runtime.scan().failures()) lines.add(failure.file() + ": " + failure.reason());
            status = lines.isEmpty() ? "没有导入或运行错误。实际显示仍需匹配模型 UV。" : String.join(" | ", lines);
        }).bounds(left + (cell + 4) * 3, bottom, cell, 20).build());
        addRenderableWidget(Button.builder(Component.literal("打开目录"), b -> {
            try { java.nio.file.Files.createDirectories(runtime.library()); net.minecraft.Util.getPlatform().openFile(runtime.library().toFile()); }
            catch (java.io.IOException e) { status = e.getMessage(); }
        }).bounds(left + (cell + 4) * 4, bottom, cell, 20).build());
        addRenderableWidget(Button.builder(Component.literal("完成"), b -> onClose()).bounds(left + (cell + 4) * 5, bottom, cell, 20).build());
    }

    private int rows() { return Math.max(1, (height - 188) / 24); }

    @Override public void tick() {
        super.tick();
        if (displayedScan != runtime.scan()) {
            applySelectors();
            rebuildWidgets();
        }
    }

    private void applySelectors() {
        if (characters != null) runtime.settings().characterModel = characters.getValue().trim();
        if (scenes != null) runtime.settings().sceneModel = scenes.getValue().trim();
    }

    private void importPack() {
        if (importing || importPath == null || importPath.getValue().isBlank()) return;
        String path = importPath.getValue().trim();
        if (path.startsWith("\"") && path.endsWith("\"") && path.length() >= 2) path = path.substring(1, path.length() - 1);
        final String input = path;
        importing = true;
        status = "正在导入…";
        CompletableFuture.supplyAsync(() -> {
            try {
                Path dest = FxPackLibrary.importPack(Path.of(input), runtime.library());
                return new ImportOutcome("已导入 " + dest.getFileName(), dest.getFileName().toString(), null);
            } catch (Exception e) {
                return new ImportOutcome(null, null, e.getMessage());
            }
        }).thenAccept(outcome -> Minecraft.getInstance().execute(() -> {
            importing = false;
            if (outcome.error() != null) {
                status = "导入失败: " + outcome.error();
                return;
            }
            if (Minecraft.getInstance().screen == this) applySelectors();
            if (outcome.importedDir() != null) expanded.add(outcome.importedDir());
            reloadLibrary(outcome.message(), outcome.importedDir());
        }));
    }

    private record ImportOutcome(String message, String importedDir, String error) { }

    private void reloadLibrary(String message, String importedDir) {
        status = message + "；正在扫描效果库…";
        runtime.reload(success -> {
            if (success && importedDir != null) {
                String prefix = importedDir + "/";
                FxEffect importedStyle = runtime.scan().effects().stream()
                        .filter(e -> e.kind() == FxEffect.Kind.STYLE_PACK && e.id().startsWith(prefix))
                        .findFirst().orElse(null);
                if (importedStyle != null) {
                    styleModel.selectPreset(importedStyle.id());
                    runtime.save();
                    status = "已导入并自动启用 StylePack: " + importedStyle.name();
                } else {
                    status = message + "；支持 " + runtime.scan().effects().size() + " 个效果，未适配 " + runtime.scan().failures().size() + " 个。";
                }
            } else {
                status = success
                        ? message + "；支持 " + runtime.scan().effects().size() + " 个效果，未适配 " + runtime.scan().failures().size() + " 个。"
                        : message + "；扫描失败，详见诊断。";
            }
            if (Minecraft.getInstance().screen == this) rebuildWidgets();
        });
    }

    @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(graphics, mouseX, mouseY, partialTick);
        super.render(graphics, mouseX, mouseY, partialTick);
        int panel = Math.min(480, width - 16), left = Math.max(8, (width - panel) / 2);
        graphics.drawCenteredString(font, title, width / 2, 10, 0xffffff);

        if (styleTuneTab) {
            int previewY = 166;
            int previewBottom = height - 60;
            if (previewBottom > previewY + 24) {
                graphics.fill(left, previewY, left + panel, previewBottom, 0x80181C24);
                FxEffect active = styleModel.activeEffect();
                String header = "材质部位语义匹配 (" + (active == null ? "原版关闭" : active.name()) + ")";
                graphics.drawString(font, font.plainSubstrByWidth(header, panel - 12), left + 6, previewY + 5, 0xFFE082, false);
                var matches = styleModel.previewMaterialMatches(previewMaterialNames);
                int rowY = previewY + 19;
                for (var m : matches) {
                    if (rowY + 11 > previewBottom - 4) break;
                    String line = String.format(Locale.ROOT, "#%d %s -> [%s] (%s) | 描边:%.1fpx 边缘光:%.2f 色阶:%d",
                            m.index(), m.materialName(), m.matchedCategory(), m.matchedSource(),
                            m.effectiveOutlineWidthPx(), m.effectiveRimIntensity(), m.effectiveToonSteps());
                    graphics.drawString(font, font.plainSubstrByWidth(line, panel - 12), left + 6, rowY, 0xE0E6F0, false);
                    rowY += 12;
                }
            }
        } else {
            graphics.drawString(font, "模型范围：", left, 76, 0xdddddd);
            graphics.drawString(font, "人物目录名               场景目录名（* = 全部）", left + 78, 92, 0xaaaaaa);
        }

        var lines = font.split(Component.literal(status), panel);
        for (int i = 0; i < Math.min(2, lines.size()); i++) {
            graphics.drawString(font, lines.get(i), left, height - 55 + i * 10, 0xcccccc);
        }
    }

    @Override public void onClose() { applySelectors(); runtime.save(); Minecraft.getInstance().setScreen(parent); }
    @Override public boolean isPauseScreen() { return false; }

    private static double normalize(float val, float min, float max) {
        return Math.max(0.0, Math.min(1.0, (val - min) / Math.max(max - min, 0.0001f)));
    }

    private static float denormalize(double t, float min, float max) {
        return (float) (min + Math.max(0.0, Math.min(1.0, t)) * (max - min));
    }

    private static final class StyleSlider extends AbstractSliderButton {
        private final DoubleFunction<Component> labelProvider;
        private final DoubleConsumer onApply;

        StyleSlider(int x, int y, int width, int height, double initialValue,
                    DoubleFunction<Component> labelProvider, DoubleConsumer onApply) {
            super(x, y, width, height, labelProvider.apply(initialValue), initialValue);
            this.labelProvider = labelProvider;
            this.onApply = onApply;
        }

        @Override
        protected void updateMessage() {
            setMessage(labelProvider.apply(this.value));
        }

        @Override
        protected void applyValue() {
            onApply.accept(this.value);
        }
    }
}
