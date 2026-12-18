package com.shiroha.mmdskin.render.effectpack;

import com.shiroha.mmdskin.config.PathConstants;
import com.shiroha.mmdskin.render.port.IrisBackend;
import com.shiroha.mmdskin.render.scene.RenderScene;
import com.shiroha.mmdskin.texture.runtime.TextureRepository;
import net.minecraft.client.Minecraft;
import org.apache.logging.log4j.LogManager;
import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** 仅在客户端渲染线程访问；磁盘扫描和纹理加载不进入逐材质的热路径。 */
public final class EffectPackRuntime {
    private static final IrisBackend IRIS = IrisBackend.current();
    private static final int MAX_TEXTURE_PIXELS = 128 * 1024 * 1024 / 4;
    private static final int MAX_TEXTURE_ENTRIES = 256;
    private static final Executor SCAN_WORKER = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "mmd-effect-pack-scanner");
        thread.setDaemon(true);
        return thread;
    });
    private static EffectPackRuntime instance;
    private final Path library;
    private final Path config;
    private final Executor scanWorker;
    private final Executor publishExecutor;
    private EffectPackSettings settings;
    private FxPackLibrary.Scan scan = new FxPackLibrary.Scan(List.of(), List.of());
    private Map<String, FxEffect> effects = Map.of();
    private final Map<String, Integer> textures = new LinkedHashMap<>();
    private int texturePixels;
    private final Map<String, String> problems = new LinkedHashMap<>();
    private FxEffect current;
    private List<MaterialEffectRule> materialRules = List.of();
    private FxProgram program = FxProgram.EMPTY;
    private boolean worldScene;
    private boolean scanning;
    private Consumer<Boolean> pendingReload;

    private EffectPackRuntime() {
        this(PathConstants.getSkinRootDir().toPath().resolve("effectpacks"),
                PathConstants.getConfigRootPath().resolve("effectpacks.json"),
                SCAN_WORKER, Minecraft.getInstance()::execute);
    }

    EffectPackRuntime(Path library, Path config, Executor scanWorker, Executor publishExecutor) {
        this.library = library;
        this.config = config;
        this.scanWorker = scanWorker;
        this.publishExecutor = publishExecutor;
        try { settings = EffectPackSettings.load(config); }
        catch (Exception e) { settings = new EffectPackSettings(); problem("config", "配置读取失败: " + e.getMessage()); }
        reload();
    }

    public static EffectPackRuntime get() {
        if (instance == null) instance = new EffectPackRuntime();
        return instance;
    }
    public static EffectPackRuntime active() { return instance; }
    public Path library() { return library; }
    public Path config() { return config; }
    public EffectPackSettings settings() { return settings; }
    public FxPackLibrary.Scan scan() { return scan; }
    public List<String> problems() { return List.copyOf(problems.values()); }
    public FxEffect effect(String id) {
        if (id == null || id.isEmpty()) return null;
        FxEffect found = effects.get(id);
        return found != null ? found : StylePackImporter.builtin(id);
    }
    public FxEffect current() { return current; }
    public boolean enabled() { return program.enabled(); }
    public FxProgram program() { return program; }
    public FxEffect materialEffect(int index, String name) {
        FxEffect selected = current;
        for (MaterialEffectRule rule : materialRules) if (rule.matches(index, name)) { selected = effect(rule.effect()); break; }
        if (selected != null && selected.kind() == FxEffect.Kind.WORLD_GRAPH) {
            problem("graph-model:" + selected.id(), "多 pass 渲染图只能用于世界画面: " + selected.name());
            return null;
        }
        return deduplicateWorld(selected);
    }
    private FxEffect deduplicateWorld(FxEffect effect) {
        return effect != null && effect.supportsWorld() && worldScene && world() != null && effect.id().equals(world().id()) ? null : effect;
    }
    public FxEffect world() {
        FxEffect result = effects.get(settings.world);
        return result != null && result.supportsWorld() ? result : null;
    }

    public void save() {
        try { settings.save(config); problems.remove("save"); problems.remove("config"); }
        catch (IOException e) { problem("save", "配置保存失败: " + e.getMessage()); }
    }

    public void reload() {
        reload(success -> { });
    }

    public void reload(Consumer<Boolean> completion) {
        if (scanning) {
            pendingReload = completion;
            return;
        }
        scanning = true;
        CompletableFuture.supplyAsync(() -> {
            try {
                return FxPackLibrary.scan(library);
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }, scanWorker).whenCompleteAsync((result, error) -> {
            scanning = false;
            if (pendingReload != null) {
                var pending = pendingReload;
                pendingReload = null;
                reload(pending);
                return;
            }
            if (error == null) publish(result);
            else problem("scan", "效果库扫描失败: " + error.getCause());
            completion.accept(error == null);
        }, publishExecutor);
    }

    private void publish(FxPackLibrary.Scan result) {
        releaseTextures();
        FxSceneColor.release();
        WorldColorEffect.release();
        problems.keySet().removeIf(key -> !key.equals("config") && !key.equals("save"));
        scan = result;
        var next = new LinkedHashMap<String, FxEffect>();
        for (FxEffect preset : StylePackImporter.builtinPresets()) next.put(preset.id(), preset);
        for (FxEffect effect : scan.effects()) next.put(effect.id(), effect);
        effects = Map.copyOf(next);
        for (String id : new String[]{settings.characters, settings.scenes, settings.world})
            if (!id.isEmpty() && !effects.containsKey(id)) problem("missing:" + id, "所选效果未加载: " + id);
        java.util.stream.Stream.concat(settings.characterMaterials.values().stream(), settings.sceneMaterials.values().stream())
                .flatMap(List::stream).map(MaterialEffectRule::effect).filter(id -> !id.isEmpty() && !effects.containsKey(id))
                .forEach(id -> problem("missing:" + id, "材质绑定的效果未加载: " + id));
        FxEffect worldEffect = effect(settings.world);
        if (worldEffect != null && !worldEffect.supportsWorld()) problem("world-kind", "所选效果只有模型材质通道，无法作用于世界: " + worldEffect.name());
    }

    public Scope enter(RenderScene scene, String model) {
        Scope previous = new Scope(current, materialRules, program, worldScene);
        current = null;
        materialRules = List.of();
        program = FxProgram.EMPTY;
        worldScene = scene != null && scene.isWorldScene();
        if (scene != null && scene.sceneType() != RenderScene.SceneType.ITEM) {
            boolean placed = scene.isPlacedScene();
            String selector = placed ? settings.sceneModel : settings.characterModel;
            if (EffectPackSettings.matches(selector, model)) current = effect(placed ? settings.scenes : settings.characters);
            materialRules = settings.rules(placed, model);
            current = deduplicateWorld(current);
            var active = new java.util.ArrayList<FxEffect>();
            active.add(current);
            for (var rule : materialRules) active.add(deduplicateWorld(effect(rule.effect())));
            if (!IRIS.isShadowPass()) program = FxProgram.of(active);
        }
        return previous;
    }

    public boolean hasExternalAlpha() {
        if (current != null && current.channels().containsKey("ALPHA")) return true;
        return materialRules.stream().map(r -> effect(r.effect())).filter(java.util.Objects::nonNull)
                .anyMatch(e -> e.channels().containsKey("ALPHA"));
    }

    public final class Scope implements AutoCloseable {
        private final FxEffect previous;
        private final List<MaterialEffectRule> previousRules;
        private final FxProgram previousProgram;
        private final boolean previousWorld;
        private Scope(FxEffect previous, List<MaterialEffectRule> rules, FxProgram program, boolean world) {
            this.previous = previous; previousRules = rules; previousProgram = program; previousWorld = world;
        }
        @Override public void close() { current = previous; materialRules = previousRules; program = previousProgram; worldScene = previousWorld; }
    }

    public String colorFunction() {
        return program.colorFunction();
    }
    public String variantKey() {
        return program.key();
    }

    public int texture(FxEffect effect, FxEffect.Channel channel) {
        return channel == null ? 0 : texture(effect, channel.file());
    }

    public int texture(FxEffect effect, String relativeFile) {
        if (effect == null || effect.root() == null || relativeFile == null || relativeFile.isBlank()) return 0;
        String path;
        try {
            path = FxPaths.resolve(effect.root(), effect.root(), relativeFile).toString();
        } catch (IOException e) {
            problem("texture:" + relativeFile, "FX 贴图路径不合法: " + relativeFile);
            return 0;
        }
        Integer existing = textures.get(path);
        if (existing != null) return existing;
        if (textures.size() >= MAX_TEXTURE_ENTRIES) {
            problem("texture-budget", "FX 贴图数量超过 256 张");
            return 0;
        }
        var texture = TextureRepository.getEffectTexture(path, effect.id(),
                Math.min(4096 * 4096, MAX_TEXTURE_PIXELS - texturePixels));
        int id = texture == null ? 0 : texture.tex;
        if (id > 0) {
            TextureRepository.addRef(path);
            texturePixels += texture.width * texture.height;
        } else {
            problem("texture:" + path, "FX 贴图加载失败或超出预算: " + relativeFile);
        }
        textures.put(path, id);
        return id;
    }

    public void problem(String key, String message) {
        if (!message.equals(problems.put(key, message))) LogManager.getLogger().warn("[MMD FX] {}", message);
        while (problems.size() > 32) problems.remove(problems.keySet().iterator().next());
    }
    private void releaseTextures() {
        textures.forEach((path, id) -> { if (id > 0) TextureRepository.release(path); });
        textures.clear();
        texturePixels = 0;
    }

    public static void release() { if (instance != null) instance.releaseTextures(); FxSceneColor.release(); }
}
