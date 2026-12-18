package com.shiroha.mmdskin.render.effectpack;

import com.shiroha.mmdskin.render.scene.RenderScene;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import static org.junit.jupiter.api.Assertions.*;

class StylePackImporterTest {
    @TempDir Path temporary;

    @Test void parsesValidStylePackWithTexturesAndResolvesThreeTiers() throws Exception {
        Path packRoot = temporary.resolve("library/zzz_pack");
        Files.createDirectories(packRoot.resolve("textures"));
        Files.write(packRoot.resolve("textures/ramp.png"), new byte[]{1, 2, 3});
        Files.write(packRoot.resolve("textures/face_sdf.png"), new byte[]{4, 5, 6});

        String json = """
                {
                  "schema_version": 1,
                  "id": "zzz-custom",
                  "name": "绝区零测试风格",
                  "author": "mmd-lite-core",
                  "version": "1.0.0",
                  "preset_family": "zzz",
                  "channel_packing": "zzz_mask",
                  "global": {
                    "toon_steps": 3,
                    "transition_softness": 0.08,
                    "shadow_tint": [0.72, 0.68, 0.90],
                    "shadow_saturation_boost": 1.28,
                    "rim": { "mode": "depth_offset", "power": 4.0, "intensity": 0.68, "color": [0.92, 0.96, 1.0], "lit_mask": 0.45 },
                    "outline": { "enabled": true, "width_px": 1.8, "albedo_mix": 0.68, "tint": [0.10, 0.08, 0.15], "hue_shift": -0.02 },
                    "tonemap": { "op": "stylized_filmic", "exposure": 1.06, "vibrance": 1.18 },
                    "ramp_texture": "textures/ramp.png"
                  },
                  "profiles": {
                    "face": {
                      "category": "face",
                      "use_sdf": true,
                      "sdf_texture": "textures/face_sdf.png",
                      "sdf_softness": 0.04,
                      "face_sphere_normal_blend": 0.85,
                      "outline_width_scale": 0.85
                    },
                    "hair": {
                      "category": "hair",
                      "specular_model": "angel_ring",
                      "angel_ring_intensity": 0.58,
                      "angel_ring_width": 0.16,
                      "angel_ring_color": [0.96, 0.98, 1.0]
                    },
                    "metal": {
                      "category": "metal",
                      "toon_steps": 4,
                      "rim_intensity_scale": 1.35
                    }
                  },
                  "bindings": [
                    { "match": { "indices": [4], "keywords": ["buckle"] }, "profile": "metal" }
                  ]
                }
                """;
        Path file = packRoot.resolve("zzz.stylepack.json");
        Files.writeString(file, json);

        FxPackLibrary.Scan scan = FxPackLibrary.scan(temporary.resolve("library"));
        assertTrue(scan.failures().isEmpty(), scan.failures().toString());
        assertEquals(1, scan.effects().size());

        FxEffect effect = scan.effects().getFirst();
        assertEquals(FxEffect.Kind.STYLE_PACK, effect.kind());
        assertFalse(effect.supportsWorld());
        assertEquals("绝区零测试风格", effect.name());

        FxEffect.StylePackData data = effect.stylePack();
        assertNotNull(data);
        assertEquals("zzz", data.presetFamily());
        assertEquals(3, data.toonSteps());
        assertEquals(0.08f, data.transitionSoftness(), 1e-5f);
        assertArrayEquals(new float[]{0.72f, 0.68f, 0.90f}, data.shadowTint(), 1e-5f);
        assertEquals(1.28f, data.shadowSaturationBoost(), 1e-5f);
        assertEquals("depth_offset", data.rimMode());
        assertEquals("stylized_filmic", data.toneMapOp());
        assertEquals("textures/ramp.png", data.rampTexture());
        assertEquals("textures/face_sdf.png", data.sdfTexture());
        assertTrue(data.useSdf());
        assertEquals("angel_ring", data.hairSpecularModel());

        var face = data.resolveMaterial(0, "顔");
        assertEquals("face", face.category());
        assertTrue(face.useSdf());
        assertEquals("textures/face_sdf.png", face.sdfTexture());
        assertEquals(0.85f, face.faceSphereNormalBlend(), 1e-5f);
        assertEquals(1.8f * 0.85f, face.outlineWidthPx(), 1e-5f);

        var hair = data.resolveMaterial(1, "前髪");
        assertEquals("hair", hair.category());
        assertEquals("angel_ring", hair.hairSpecularModel());
        assertEquals(0.58f, hair.angelRingIntensity(), 1e-5f);

        var overridden = data.resolveMaterial(4, "上着");
        assertEquals("metal", overridden.category());
        assertEquals(4, overridden.toonSteps());
        assertEquals(0.68f * 1.35f, overridden.rimIntensity(), 1e-4f);
    }

    @Test void fallsBackToSafeDefaultsWhenOptionalFieldsAreOmitted() throws Exception {
        Path packRoot = temporary.resolve("library/minimal");
        Files.createDirectories(packRoot);
        Path file = packRoot.resolve("minimal.stylepack.json");
        Files.writeString(file, "{\"schema_version\": 1, \"id\": \"minimal-pack\"}");

        FxEffect effect = StylePackImporter.parse(packRoot, file, Files.readString(file), "minimal/minimal.stylepack.json");
        FxEffect.StylePackData data = effect.stylePack();
        assertNotNull(data);
        assertEquals("custom", data.presetFamily());
        assertEquals("standard_pmx", data.channelPacking());
        assertEquals(2, data.toonSteps());
        assertEquals(0.15f, data.transitionSoftness(), 1e-5f);
        assertArrayEquals(new float[]{0.80f, 0.78f, 0.88f}, data.shadowTint(), 1e-5f);
        assertEquals(1.05f, data.shadowSaturationBoost(), 1e-5f);
        assertEquals("fresnel", data.rimMode());
        assertEquals(3.5f, data.rimPower(), 1e-5f);
        assertEquals(0.35f, data.rimIntensity(), 1e-5f);
        assertTrue(data.outlineEnabled());
        assertEquals(1.4f, data.outlineWidthPx(), 1e-5f);
        assertEquals("none", data.toneMapOp());
        assertEquals(1.0f, data.exposure(), 1e-5f);
        assertEquals(1.0f, data.vibrance(), 1e-5f);
        assertNull(data.rampTexture());
        assertNull(data.sdfTexture());

        // 未声明 face profile 时，面部自动获得默认 0.72 球面法线混合
        var face = data.resolveMaterial(0, "Face");
        assertEquals("face", face.category());
        assertEquals(0.72f, face.faceSphereNormalBlend(), 1e-5f);
    }

    @Test void rejectsPathTraversalAndMissingOrUnsafeTextures() throws Exception {
        Path library = temporary.resolve("library");
        Path packRoot = library.resolve("evil");
        Files.createDirectories(packRoot);
        Files.write(temporary.resolve("secret.png"), new byte[]{9});

        String parentEscape = """
                {
                  "schema_version": 1,
                  "id": "evil-traversal",
                  "global": { "ramp_texture": "../../secret.png" }
                }
                """;
        Path file = packRoot.resolve("bad.stylepack.json");
        Files.writeString(file, parentEscape);
        assertThrows(IOException.class, () -> StylePackImporter.parse(packRoot, file, parentEscape, "evil/bad.stylepack.json"));

        String absWin = """
                {
                  "schema_version": 1,
                  "id": "evil-abs",
                  "profiles": { "face": { "category": "face", "use_sdf": true, "sdf_texture": "C:\\\\secret.png" } }
                }
                """;
        assertThrows(IOException.class, () -> StylePackImporter.parse(packRoot, file, absWin, "evil/bad.stylepack.json"));

        String badExt = """
                {
                  "schema_version": 1,
                  "id": "evil-ext",
                  "global": { "ramp_texture": "payload.exe" }
                }
                """;
        Files.write(packRoot.resolve("payload.exe"), new byte[]{1});
        assertThrows(IOException.class, () -> StylePackImporter.parse(packRoot, file, badExt, "evil/bad.stylepack.json"));

        String missingTex = """
                {
                  "schema_version": 1,
                  "id": "missing-tex",
                  "global": { "ramp_texture": "textures/not_found.png" }
                }
                """;
        assertThrows(IOException.class, () -> StylePackImporter.parse(packRoot, file, missingTex, "evil/bad.stylepack.json"));

        String badSchema = "{\"schema_version\": 2, \"id\": \"future\"}";
        assertThrows(IOException.class, () -> StylePackImporter.parse(packRoot, file, badSchema, "evil/bad.stylepack.json"));

        FxPackLibrary.Scan scan = FxPackLibrary.scan(library);
        assertTrue(scan.effects().isEmpty());
        assertEquals(1, scan.failures().size());
    }

    @Test void parsesShippedPresetFixturesAndImportsZipArchiveWithTraversalProtection() throws Exception {
        for (String fixture : List.of("zzz_urban.stylepack.json", "hsr_starrail.stylepack.json", "genshin_teyvat.stylepack.json")) {
            String src = readResource("/stylepacks/" + fixture);
            Path root = temporary.resolve("fixtures");
            Files.createDirectories(root);
            FxEffect parsed = StylePackImporter.parse(root, root.resolve(fixture), src, "fixtures/" + fixture);
            assertEquals(FxEffect.Kind.STYLE_PACK, parsed.kind());
            assertNotNull(parsed.stylePack());
            assertTrue(parsed.stylePack().profiles().containsKey("face"));
            assertTrue(parsed.stylePack().profiles().containsKey("hair"));
        }

        String hsrSrc = readResource("/stylepacks/hsr_starrail.stylepack.json");
        Path hsrRoot = temporary.resolve("fixtures-hsr");
        Files.createDirectories(hsrRoot);
        FxEffect hsrFixture = StylePackImporter.parse(hsrRoot, hsrRoot.resolve("hsr_starrail.stylepack.json"), hsrSrc, "fixtures/hsr_starrail.stylepack.json");
        FxEffect.StylePackData hsrData = hsrFixture.stylePack();
        assertNotNull(hsrData);
        assertEquals("anime_aces", hsrData.toneMapOp());
        assertEquals("depth_offset", hsrData.rimMode());
        assertEquals(1.6f, hsrData.rimDepthFresnelSoftness(), 1e-4f);
        assertEquals(0.42f, hsrData.rampCoolWarmMix(), 1e-4f);
        assertEquals(0.28f, hsrData.rimShadowIntensity(), 1e-4f);
        assertTrue(hsrData.profiles().containsKey("stocking"));
        var metalArmor = hsrData.resolveMaterial(0, "Metal_Armor");
        assertEquals("metal", metalArmor.category());
        assertNotNull(metalArmor.roughnessOverride());
        assertEquals(0.24f, metalArmor.roughnessOverride(), 1e-4f);
        assertEquals(0.20f, hsrData.resolveMaterial(1, "Coat_Cloth").softBandWeight(), 1e-4f);
        assertEquals("stocking", hsrData.resolveMaterial(2, "leg_stocking").category());
        assertEquals("skin", hsrData.resolveMaterial(3, "skin_leg").category());

        // .zip 风格包导入与跨目录 Slip 拒绝
        Path zipGood = temporary.resolve("good_style.zip");
        try (var out = new ZipOutputStream(Files.newOutputStream(zipGood))) {
            out.putNextEntry(new ZipEntry("pack/hero.stylepack.json"));
            out.write(readResource("/stylepacks/zzz_urban.stylepack.json").getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        Path library = temporary.resolve("zip-lib");
        Path dest = FxPackLibrary.importPack(zipGood, library);
        FxPackLibrary.Scan scan = FxPackLibrary.scan(library);
        assertTrue(Files.isDirectory(dest));
        assertTrue(scan.failures().isEmpty());
        assertEquals(1, scan.effects().size());
        assertEquals(FxEffect.Kind.STYLE_PACK, scan.effects().getFirst().kind());

        Path zipEvil = temporary.resolve("evil_slip.zip");
        try (var out = new ZipOutputStream(Files.newOutputStream(zipEvil))) {
            out.putNextEntry(new ZipEntry("../escape.stylepack.json"));
            out.write("{\"schema_version\":1,\"id\":\"slip\"}".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        assertThrows(IOException.class, () -> FxPackLibrary.importPack(zipEvil, library));
    }

    @Test void screenModelSwitchesBuiltinsImportsExternalAndPersistsOverrides() throws Exception {
        Path library = temporary.resolve("library");
        Path config = temporary.resolve("config/effectpacks.json");
        Path inputDir = temporary.resolve("external");
        Files.createDirectories(inputDir.resolve("tex"));
        Files.write(inputDir.resolve("tex/ramp.png"), new byte[]{1, 2});
        Files.writeString(inputDir.resolve("custom.stylepack.json"), """
                {
                  "schema_version": 1,
                  "id": "ext-style",
                  "name": "外部风格包",
                  "preset_family": "genshin",
                  "global": { "ramp_texture": "tex/ramp.png", "outline": { "width_px": 2.0 } }
                }
                """);

        var settings = EffectPackSettings.load(config);
        var model = new StylePackScreenModel(library, config, settings, FxPackLibrary.scan(library), null, null);

        model.selectPreset("builtin:zzz");
        assertEquals("zzz", model.activeStyleData().presetFamily());
        var zzzMatches = model.previewMaterialMatches(List.of("顔", "前髪", "目", "皮衣_jacket", "金属装飾"));
        assertEquals("face", zzzMatches.get(0).matchedCategory());
        assertEquals("hair", zzzMatches.get(1).matchedCategory());
        assertEquals("eye", zzzMatches.get(2).matchedCategory());
        assertTrue(FxEffect.StylePackData.hasLeatherHint("皮衣_jacket"));
        assertEquals("metal", zzzMatches.get(4).matchedCategory());

        var importRes = model.importExternalPack(inputDir.resolve("custom.stylepack.json"));
        assertTrue(importRes.success(), importRes.message());
        assertEquals("外部风格包", model.activeEffect().name());

        model.setToonStepsOverride(4);
        model.setOutlineWidthScale(1.5f);
        model.setRimIntensityScale(0.8f);
        model.save();

        var reloaded = EffectPackSettings.load(config);
        assertEquals(importRes.selectedId(), reloaded.characters);
        assertEquals(4, reloaded.styleOverrides.toonSteps);
        assertEquals(1.5f, reloaded.styleOverrides.outlineWidthScale, 1e-5f);
        assertEquals(0.8f, reloaded.styleOverrides.rimIntensityScale, 1e-5f);

        FxProgram program = FxProgram.of(List.of(model.activeEffect()));
        assertTrue(program.hasStylePack());
        assertTrue(program.hasStyleRamp());
        assertFalse(program.key().isEmpty());
    }

    @Test void runtimeResolvesBuiltinPresetsAndPerMaterialStyleOverrides() throws Exception {
        Path library = temporary.resolve("rt-lib");
        Path config = temporary.resolve("rt-cfg/effectpacks.json");
        Files.createDirectories(library);
        var runtime = new EffectPackRuntime(library, config, Runnable::run, Runnable::run);

        assertEquals(4, StylePackImporter.builtinPresets().size());
        runtime.settings().characters = "builtin:zzz";
        runtime.settings().bind(false, "EllenJoe", 2, "Hair", "builtin:hsr");
        runtime.settings().bind(false, "EllenJoe", 5, "InvisibleHelper", "");
        runtime.save();

        try (var scope = runtime.enter(RenderScene.WORLD, "EllenJoe")) {
            assertTrue(runtime.enabled());
            assertTrue(runtime.program().hasStylePack());
            assertTrue(runtime.program().hasStyleDepthRim());
            assertEquals("builtin:zzz", runtime.materialEffect(0, "顔").id());
            assertEquals("builtin:hsr", runtime.materialEffect(2, "Hair").id());
            assertNull(runtime.materialEffect(5, "InvisibleHelper"));
        }
    }

    @Test void parsesHsrPresetWithStockingAndAnimeAcesFields() throws Exception {
        FxEffect hsr = StylePackImporter.builtin("builtin:hsr");
        assertNotNull(hsr);
        FxEffect.StylePackData data = hsr.stylePack();
        assertNotNull(data);
        assertEquals("anime_aces", data.toneMapOp());
        assertEquals("depth_offset", data.rimMode());
        assertEquals(0.42f, data.rampCoolWarmMix(), 1e-4f);
        assertEquals(0.28f, data.rimShadowIntensity(), 1e-4f);
        assertEquals(0.55f, data.rimDepthFresnelSoftness(), 1e-4f);

        FxEffect.StylePackData.ResolvedMaterial stocking = data.resolveMaterial(0, "黑丝袜_stocking");
        assertEquals("stocking", stocking.category());
        assertEquals(8, stocking.categoryCode());
        assertEquals(2.5f, stocking.stockingPower(), 1e-4f);
        assertEquals(0.62f, stocking.specularStepThreshold(), 1e-4f);

        FxEffect.StylePackData.ResolvedMaterial eye = data.resolveMaterial(1, "Iris_眼瞳");
        assertEquals("eye", eye.category());
        assertEquals(0.85f, eye.eyeAlwaysLit(), 1e-4f);

        FxEffect.StylePackData.ResolvedMaterial hair = data.resolveMaterial(2, "Hair_前发");
        assertEquals("hair", hair.category());
        assertTrue(hair.hairViewFlowSpecular());
        assertTrue(hair.bangsShadow());

        assertEquals("stocking", FxEffect.StylePackData.classifyCategory("leg_tights"));
        assertEquals("skin", FxEffect.StylePackData.classifyCategory("leg_skin"));

        Path hsrLib = temporary.resolve("hsr_lib/hsr_pack");
        Files.createDirectories(hsrLib);
        Files.writeString(hsrLib.resolve("hsr_custom.stylepack.json"), """
                {
                  "schema_version": 1,
                  "id": "hsr-test",
                  "name": "HSR 深度特性测试",
                  "global": {
                    "ramp_cool_warm_mix": 0.42,
                    "rim_shadow_intensity": 0.28,
                    "rim_depth_fresnel_softness": 0.55,
                    "rim": { "mode": "depth_offset" },
                    "tonemap": { "op": "anime_aces" }
                  },
                  "profiles": {
                    "stocking": {
                      "category": "stocking",
                      "stocking_power": 2.6,
                      "specular_step_threshold": 0.60,
                      "soft_band_weight": 0.25
                    }
                  }
                }
                """);
        FxPackLibrary.Scan scan = FxPackLibrary.scan(temporary.resolve("hsr_lib"));
        assertTrue(scan.failures().isEmpty(), scan.failures().toString());
        FxEffect loaded = scan.effects().getFirst();
        assertEquals("anime_aces", loaded.stylePack().toneMapOp());
        FxEffect.StylePackData.ResolvedMaterial customStocking = loaded.stylePack().resolveMaterial(0, "leg_stocking");
        assertEquals("stocking", customStocking.category());
        assertEquals(2.6f, customStocking.stockingPower(), 1e-4f);
        assertEquals(0.25f, customStocking.softBandWeight(), 1e-4f);
    }

    private static String readResource(String path) throws IOException {
        try (InputStream stream = StylePackImporterTest.class.getResourceAsStream(path)) {
            assertNotNull(stream, "Missing classpath resource: " + path);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
